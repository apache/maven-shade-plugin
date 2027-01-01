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
package org.apache.maven.plugins.shade.resource;

import java.io.BufferedReader;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.io.OutputStream;
import java.io.StringReader;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.Collections;
import java.util.List;
import java.util.Properties;
import java.util.jar.JarEntry;
import java.util.jar.JarFile;
import java.util.jar.JarInputStream;
import java.util.jar.JarOutputStream;
import java.util.stream.Collectors;
import java.util.zip.ZipEntry;

import org.apache.maven.plugins.shade.relocation.Relocator;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Test for {@link GroovyResourceTransformer}.
 *
 */
public class GroovyResourceTransformerTest {

    private static InputStream stream(Properties props) throws Exception {
        ByteArrayOutputStream baos = new ByteArrayOutputStream();
        props.store(baos, null);
        return new ByteArrayInputStream(baos.toByteArray());
    }

    private static InputStream module(
            String name, String version, String extensionClasses, String staticExtensionClasses) throws Exception {
        Properties desc = new Properties();
        desc.setProperty("moduleName", name);
        desc.setProperty("moduleVersion", version);
        if (extensionClasses != null) {
            desc.setProperty("extensionClasses", extensionClasses);
        }
        if (staticExtensionClasses != null) {
            desc.setProperty("staticExtensionClasses", staticExtensionClasses);
        }
        return stream(desc);
    }

    private static Properties transform(GroovyResourceTransformer transformer) throws Exception {
        File tempJar = Files.createTempFile("shade.", ".jar").toFile();
        tempJar.deleteOnExit();

        try (OutputStream fos = Files.newOutputStream(tempJar.toPath());
                JarOutputStream jaos = new JarOutputStream(fos)) {
            transformer.modifyOutputStream(jaos);
        }

        Properties desc = null;
        try (JarFile jar = new JarFile(tempJar)) {
            ZipEntry entry = jar.getEntry(GroovyResourceTransformer.EXT_MODULE_NAME);
            if (entry != null) {
                desc = new Properties();
                desc.load(jar.getInputStream(entry));
            }
        }
        return desc;
    }

    @Test
    public void testFilter() {
        GroovyResourceTransformer transformer = new GroovyResourceTransformer();
        assertTrue(transformer.canTransformResource(GroovyResourceTransformer.EXT_MODULE_NAME));
        assertTrue(transformer.canTransformResource(GroovyResourceTransformer.EXT_MODULE_NAME_LEGACY));
        assertFalse(transformer.canTransformResource("somethingElse"));
        assertFalse(transformer.canTransformResource(JarFile.MANIFEST_NAME));
    }

    @Test
    public void testEmpty() throws Exception {
        GroovyResourceTransformer transformer = new GroovyResourceTransformer();
        assertFalse(transformer.hasTransformedResource());
        assertNull(transform(transformer));
    }

    @Test
    public void testSpecifyModuleName() throws Exception {
        GroovyResourceTransformer transformer = new GroovyResourceTransformer();
        transformer.setExtModuleName("the-module-name");
        transformer.setExtModuleVersion("2.0");
        transformer.processResource(
                GroovyResourceTransformer.EXT_MODULE_NAME,
                module("mod1", "1.0", "some.ext", "some.staticExt"),
                Collections.<Relocator>emptyList(),
                0);
        Properties desc = transform(transformer);
        assertEquals("the-module-name", desc.getProperty("moduleName"));
        assertEquals("2.0", desc.getProperty("moduleVersion"));
        assertEquals("some.ext", desc.getProperty("extensionClasses"));
        assertEquals("some.staticExt", desc.getProperty("staticExtensionClasses"));
    }

    /**
     * MSHADE-368: a descriptor without static extension classes keeps none after the module name and version are set.
     */
    @Test
    public void testSpecifyModuleNameWithoutStaticExtensions() throws Exception {
        GroovyResourceTransformer transformer = new GroovyResourceTransformer();
        transformer.setExtModuleName("shaded-groovy-sql");
        transformer.setExtModuleVersion("1.0");
        transformer.processResource(
                GroovyResourceTransformer.EXT_MODULE_NAME,
                module("groovy-sql", "4.0.0", "org.apache.groovy.sql.extensions.SqlExtensions", null),
                Collections.<Relocator>emptyList(),
                0);
        Properties desc = transform(transformer);
        assertEquals("shaded-groovy-sql", desc.getProperty("moduleName"));
        assertEquals("1.0", desc.getProperty("moduleVersion"));
        assertEquals("org.apache.groovy.sql.extensions.SqlExtensions", desc.getProperty("extensionClasses"));
        assertNull(desc.getProperty("staticExtensionClasses"));
    }

    @Test
    public void testConcatenation() throws Exception {
        GroovyResourceTransformer transformer = new GroovyResourceTransformer();
        transformer.processResource(
                GroovyResourceTransformer.EXT_MODULE_NAME,
                module("mod1", "1.0", "some.ext1", null),
                Collections.<Relocator>emptyList(),
                0);
        transformer.processResource(
                GroovyResourceTransformer.EXT_MODULE_NAME,
                module("mod2", "1.0", null, "some.staticExt1"),
                Collections.<Relocator>emptyList(),
                0);
        transformer.processResource(
                GroovyResourceTransformer.EXT_MODULE_NAME,
                module("mod3", "1.0", "", ""),
                Collections.<Relocator>emptyList(),
                0);
        transformer.processResource(
                GroovyResourceTransformer.EXT_MODULE_NAME,
                module("mod4", "1.0", "some.ext2", "some.staticExt2"),
                Collections.<Relocator>emptyList(),
                0);
        Properties desc = transform(transformer);
        assertEquals("no-module-name", desc.getProperty("moduleName"));
        assertEquals("1.0", desc.getProperty("moduleVersion"));
        assertEquals("some.ext1,some.ext2", desc.getProperty("extensionClasses"));
        assertEquals("some.staticExt1,some.staticExt2", desc.getProperty("staticExtensionClasses"));
    }

    @Test
    public void testNoDateComment() throws Exception {
        String name = " \u6a21\u7d44 \u00e9 #!:= ";
        GroovyResourceTransformer transformer = new GroovyResourceTransformer();
        transformer.setExtModuleName(name);
        transformer.processResource(
                GroovyResourceTransformer.EXT_MODULE_NAME,
                module("mod1", "1.0", "some.ext", "some.staticExt"),
                Collections.<Relocator>emptyList(),
                0);

        ByteArrayOutputStream jar = new ByteArrayOutputStream();
        try (JarOutputStream jos = new JarOutputStream(jar)) {
            transformer.modifyOutputStream(jos);
            jos.putNextEntry(new JarEntry("next"));
        }

        try (JarInputStream jis = new JarInputStream(new ByteArrayInputStream(jar.toByteArray()))) {
            assertEquals(
                    GroovyResourceTransformer.EXT_MODULE_NAME,
                    jis.getNextJarEntry().getName());
            List<String> lines = new BufferedReader(new InputStreamReader(jis, StandardCharsets.ISO_8859_1))
                    .lines()
                    .collect(Collectors.toList());
            assertEquals(4, lines.size(), lines::toString);
            assertTrue(lines.stream().noneMatch(line -> line.startsWith("#")), lines::toString);
            assertEquals("next", jis.getNextJarEntry().getName());

            Properties desc = new Properties();
            desc.load(new StringReader(String.join("\n", lines)));
            assertEquals(name, desc.getProperty("moduleName"));
            assertEquals("1.0", desc.getProperty("moduleVersion"));
            assertEquals("some.ext", desc.getProperty("extensionClasses"));
            assertEquals("some.staticExt", desc.getProperty("staticExtensionClasses"));
        }
    }
}
