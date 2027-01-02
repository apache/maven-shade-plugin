/*
 * Licensed to the Apache Software Foundation (ASF) under one
 * or more contributor license agreements.  See the NOTICE file
 * distributed with this work for additional information
 * regarding copyright ownership.  The ASF licenses this file
 * to you under the Apache License, Version 2.0 (the
 * "License"); you may not use this file except in compliance
 * with the License.  You may obtain a copy of the License at
 *
 *   http://www.apache.org/licenses/LICENSE-2.0
 *
 * Unless required by applicable law or agreed to in writing,
 * software distributed under the License is distributed on an
 * "AS IS" BASIS, WITHOUT WARRANTIES OR CONDITIONS OF ANY
 * KIND, either express or implied.  See the License for the
 * specific language governing permissions and limitations
 * under the License.
 */
package org.apache.maven.plugins.shade;

import java.io.File;
import java.io.IOException;
import java.io.InputStream;
import java.io.UncheckedIOException;
import java.net.URI;
import java.net.URL;
import java.net.URLClassLoader;
import java.nio.file.FileSystem;
import java.nio.file.FileSystems;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.ProviderNotFoundException;
import java.util.Collections;
import java.util.Enumeration;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.ServiceConfigurationError;
import java.util.Set;
import java.util.SortedSet;
import java.util.TreeSet;
import java.util.jar.JarEntry;
import java.util.jar.JarFile;
import java.util.stream.Stream;

import org.apache.maven.plugin.MojoExecutionException;
import org.objectweb.asm.ClassReader;
import org.objectweb.asm.ClassVisitor;
import org.objectweb.asm.ModuleVisitor;
import org.objectweb.asm.Opcodes;

/**
 * Release-aware ownership index for classes in a selected JDK.
 */
final class PlatformModuleIndex {
    private static final int FIRST_MODULE_RELEASE = 9;

    private static final String MODULE_INFO = "module-info.sig";

    private static final String MODULES_SUFFIX = "-modules";

    private final File jdkHome;

    private final Map<Integer, Map<String, SortedSet<String>>> classOwners = new HashMap<>();

    private final Map<Integer, Map<String, SortedSet<String>>> packageOwners = new HashMap<>();

    private final Map<Integer, Set<String>> modules = new HashMap<>();

    private final int release;

    PlatformModuleIndex(File jdkHome) throws MojoExecutionException {
        this.jdkHome = normalizeJdkHome(jdkHome);
        File javaBase = new File(this.jdkHome, "jmods/java.base.jmod");
        if (javaBase.isFile()) {
            this.release = readJmodRelease(javaBase);
            readJmodClasses();
        } else {
            this.release = readRuntimeImage();
        }
        readHistoricalReleases();
    }

    int getRelease() {
        return release;
    }

    SortedSet<String> findOwners(String className, int targetRelease) {
        Map<String, SortedSet<String>> releaseOwners = classOwners.get(targetRelease);
        if (releaseOwners == null) {
            return new TreeSet<>();
        }
        Set<String> owners = releaseOwners.get(className);
        return owners == null ? new TreeSet<String>() : new TreeSet<>(owners);
    }

    boolean hasModule(String module, int targetRelease) {
        return modules.getOrDefault(targetRelease, Collections.<String>emptySet())
                .contains(module);
    }

    private int readJmodRelease(File javaBase) throws MojoExecutionException {
        try (JarFile jmod = new JarFile(javaBase)) {
            JarEntry descriptor = jmod.getJarEntry("classes/module-info.class");
            if (descriptor == null) {
                throw invalidJdk("jmods/java.base.jmod has no module descriptor");
            }
            try (InputStream input = jmod.getInputStream(descriptor)) {
                return classRelease(new ClassReader(input).readShort(6));
            }
        } catch (IOException | IllegalArgumentException e) {
            throw new MojoExecutionException("Cannot read the module-info analysis JDK at " + jdkHome, e);
        }
    }

    private int readRuntimeImage() throws MojoExecutionException {
        if (!new File(jdkHome, "lib/modules").isFile()) {
            throw invalidJdk("missing jmods/java.base.jmod and lib/modules");
        }
        File jrtFs = new File(jdkHome, "lib/jrt-fs.jar");
        if (!jrtFs.isFile()) {
            throw invalidJdk("missing lib/jrt-fs.jar");
        }
        // The provider on modular runtimes uses java.home to open the selected image.
        // The provider JAR also lets a Java 8 runtime open it.
        try (URLClassLoader loader = new URLClassLoader(new URL[] {jrtFs.toURI().toURL()}, null);
                FileSystem image = FileSystems.newFileSystem(
                        URI.create("jrt:/"),
                        Collections.singletonMap("java.home", jdkHome.getAbsolutePath()),
                        loader)) {
            Path moduleRoot = image.getPath("/modules");
            int currentRelease;
            try (InputStream input = Files.newInputStream(moduleRoot.resolve("java.base/module-info.class"))) {
                currentRelease = classRelease(new ClassReader(input).readShort(6));
            }
            readRuntimeImageClasses(moduleRoot, currentRelease);
            return currentRelease;
        } catch (IOException
                | UncheckedIOException
                | IllegalArgumentException
                | ProviderNotFoundException
                | ServiceConfigurationError e) {
            throw new MojoExecutionException("Cannot read the runtime image for module-info analysis at " + jdkHome, e);
        }
    }

    private void readRuntimeImageClasses(Path moduleRoot, int currentRelease) throws IOException {
        try (Stream<Path> paths = Files.walk(moduleRoot)) {
            paths.filter(path -> path.toString().endsWith(".class"))
                    .map(moduleRoot::relativize)
                    .forEach(path -> {
                        String module = path.getName(0).toString();
                        String classFile = path.subpath(1, path.getNameCount()).toString();
                        if ("module-info.class".equals(classFile)) {
                            modules.computeIfAbsent(currentRelease, key -> new TreeSet<>())
                                    .add(module);
                        } else {
                            addOwner(
                                    currentRelease,
                                    classFile.substring(0, classFile.length() - ".class".length()),
                                    module);
                        }
                    });
        }
    }

    private void readHistoricalReleases() throws MojoExecutionException {
        File ctSym = new File(new File(jdkHome, "lib"), "ct.sym");
        if (!ctSym.isFile()) {
            if (release > FIRST_MODULE_RELEASE) {
                throw invalidJdk("missing lib/ct.sym");
            }
            return;
        }
        try (JarFile archive = new JarFile(ctSym)) {
            List<JarEntry> entries = Collections.list(archive.entries());
            if (usesLegacyLayout(entries)) {
                readLegacyEntries(archive, entries);
            } else {
                for (JarEntry entry : entries) {
                    String[] parts = entryParts(entry);
                    if (parts != null) {
                        readModularEntry(parts);
                    }
                }
            }
        } catch (IOException e) {
            throw new MojoExecutionException("Cannot read " + ctSym + " for module-info analysis", e);
        }
    }

    private static boolean usesLegacyLayout(List<JarEntry> entries) {
        for (JarEntry entry : entries) {
            String name = entry.getName();
            int separator = name.indexOf('/');
            if (separator > 0 && name.substring(0, separator).endsWith(MODULES_SUFFIX)) {
                return true;
            }
        }
        return false;
    }

    private void readModularEntry(String[] parts) {
        String releaseSet = parts[0];
        String module = parts[1];
        String path = parts[2];
        if (MODULE_INFO.equals(path)) {
            forEachRelease(
                    releaseSet,
                    value -> modules.computeIfAbsent(value, key -> new TreeSet<>())
                            .add(module));
        } else if (path.endsWith(".sig")) {
            String className = path.substring(0, path.length() - ".sig".length());
            forEachRelease(releaseSet, value -> addOwner(value, className, module));
        }
    }

    private static String[] entryParts(JarEntry entry) {
        if (entry.isDirectory()) {
            return null;
        }
        String[] parts = entry.getName().split("/", 3);
        return parts.length < 3 ? null : parts;
    }

    private void readLegacyEntries(JarFile archive, List<JarEntry> entries) throws IOException {
        for (JarEntry entry : entries) {
            String[] parts = entryParts(entry);
            if (parts != null && parts[0].endsWith(MODULES_SUFFIX)) {
                readLegacyModuleDescriptor(archive, entry, parts);
            }
        }
        for (JarEntry entry : entries) {
            String[] parts = entryParts(entry);
            if (parts != null && !parts[0].endsWith(MODULES_SUFFIX)) {
                readLegacyClass(parts);
            }
        }
    }

    private void readLegacyModuleDescriptor(JarFile archive, JarEntry entry, String[] parts) throws IOException {
        String releaseSet = parts[0];
        if (!MODULE_INFO.equals(parts[2])) {
            return;
        }
        String module = parts[1];
        SortedSet<String> packages = readExportedPackages(archive, entry);
        String releases = releaseSet.substring(0, releaseSet.length() - MODULES_SUFFIX.length());
        forEachRelease(releases, value -> {
            modules.computeIfAbsent(value, key -> new TreeSet<>()).add(module);
            for (String packaze : packages) {
                packageOwners
                        .computeIfAbsent(value, key -> new HashMap<>())
                        .computeIfAbsent(packaze, key -> new TreeSet<>())
                        .add(module);
            }
        });
    }

    private void readLegacyClass(String[] parts) {
        String path = parts[2];
        if (!path.endsWith(".sig")) {
            return;
        }
        String className = parts[1] + "/" + path.substring(0, path.length() - ".sig".length());
        forEachRelease(parts[0], value -> addLegacyOwner(value, className));
    }

    private static SortedSet<String> readExportedPackages(JarFile archive, JarEntry entry) throws IOException {
        SortedSet<String> packages = new TreeSet<>();
        try (InputStream input = archive.getInputStream(entry)) {
            new ClassReader(input)
                    .accept(
                            new ClassVisitor(Opcodes.ASM9) {
                                @Override
                                public ModuleVisitor visitModule(String name, int access, String version) {
                                    return new ModuleVisitor(Opcodes.ASM9) {
                                        @Override
                                        public void visitExport(String packaze, int access, String... modules) {
                                            packages.add(packaze);
                                        }

                                        @Override
                                        public void visitOpen(String packaze, int access, String... modules) {
                                            packages.add(packaze);
                                        }

                                        @Override
                                        public void visitPackage(String packaze) {
                                            packages.add(packaze);
                                        }
                                    };
                                }
                            },
                            0);
        }
        return packages;
    }

    private void addLegacyOwner(int targetRelease, String className) {
        int separator = className.lastIndexOf('/');
        String packaze = separator < 0 ? "" : className.substring(0, separator);
        SortedSet<String> owners = packageOwners
                .getOrDefault(targetRelease, Collections.emptyMap())
                .get(packaze);
        if (owners == null || owners.isEmpty()) {
            owners = classOwners.getOrDefault(release, Collections.emptyMap()).get(className);
        }
        if (owners == null || owners.isEmpty()) {
            return;
        }
        for (String owner : owners) {
            addOwner(targetRelease, className, owner);
        }
    }

    private void readJmodClasses() throws MojoExecutionException {
        File jmods = new File(jdkHome, "jmods");
        File[] files = jmods.listFiles((directory, name) -> name.endsWith(".jmod"));
        if (files == null || files.length == 0) {
            throw invalidJdk("the jmods directory is empty");
        }
        for (File file : files) {
            String module = file.getName().substring(0, file.getName().length() - ".jmod".length());
            modules.computeIfAbsent(release, key -> new TreeSet<>()).add(module);
            try (JarFile jmod = new JarFile(file)) {
                Enumeration<JarEntry> entries = jmod.entries();
                while (entries.hasMoreElements()) {
                    JarEntry entry = entries.nextElement();
                    String name = entry.getName();
                    if (!entry.isDirectory()
                            && name.startsWith("classes/")
                            && name.endsWith(".class")
                            && !"classes/module-info.class".equals(name)) {
                        addOwner(
                                release,
                                name.substring("classes/".length(), name.length() - ".class".length()),
                                module);
                    }
                }
            } catch (IOException e) {
                throw new MojoExecutionException("Cannot read " + file + " for module-info analysis", e);
            }
        }
    }

    private void forEachRelease(String releaseSet, ReleaseConsumer consumer) {
        for (int index = 0; index < releaseSet.length(); index++) {
            int value = Character.digit(releaseSet.charAt(index), 36);
            if (value >= FIRST_MODULE_RELEASE && value < release) {
                consumer.accept(value);
            }
        }
    }

    private void addOwner(int targetRelease, String className, String module) {
        classOwners
                .computeIfAbsent(targetRelease, key -> new HashMap<>())
                .computeIfAbsent(className, key -> new TreeSet<>())
                .add(module);
        modules.computeIfAbsent(targetRelease, key -> new TreeSet<>()).add(module);
    }

    private MojoExecutionException invalidJdk(String reason) {
        return new MojoExecutionException("Invalid module-info analysis JDK at " + jdkHome + ": " + reason
                + ". Configure moduleInfo.analysisJdkToolchain with a complete modular JDK.");
    }

    private static File normalizeJdkHome(File configured) {
        File home = configured == null ? new File(System.getProperty("java.home")) : configured;
        if (!new File(home, "jmods").isDirectory()
                && !new File(home, "lib/modules").isFile()
                && home.getParentFile() != null
                && new File(home.getParentFile(), "jmods").isDirectory()) {
            return home.getParentFile();
        }
        return home;
    }

    private static int classRelease(int classVersion) {
        return (classVersion & 0xFFFF) - 44;
    }

    private interface ReleaseConsumer {
        void accept(int release);
    }
}
