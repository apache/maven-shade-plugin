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
package org.apache.maven.plugins.shade.mojo;

import java.util.List;
import java.util.stream.Collectors;

import org.apache.maven.model.Dependency;
import org.eclipse.aether.artifact.DefaultArtifact;
import org.eclipse.aether.artifact.DefaultArtifactType;
import org.eclipse.aether.graph.DefaultDependencyNode;
import org.eclipse.aether.graph.DependencyNode;
import org.eclipse.aether.graph.Exclusion;
import org.eclipse.aether.util.artifact.DefaultArtifactTypeRegistry;
import org.eclipse.aether.util.graph.transformer.ConflictResolver;
import org.junit.jupiter.api.Test;

import static java.util.Arrays.asList;
import static java.util.Collections.emptyList;
import static java.util.Collections.singletonList;
import static org.junit.jupiter.api.Assertions.assertEquals;

class DependenciesExclusionResolverTest {

    private static final String GROUP = "org.example";

    private final DependencyNode root = new DefaultDependencyNode(new DefaultArtifact(GROUP, "app", "jar", "1"));

    @Test
    void shouldKeepExclusionsDeclaredInProject() {
        addTo(root, node("lib", exclusion("codec"), exclusion("text")));

        assertEquals(asList("org.example:codec", "org.example:text"), exclusionsFor(dependency("lib")));
    }

    @Test
    void shouldKeepWildcardExclusion() {
        addTo(root, node("lib", new Exclusion("*", "*", "*", "*")));

        assertEquals(singletonList("*:*"), exclusionsFor(dependency("lib")));
    }

    @Test
    void shouldKeepExclusionsDeclaredInPomOfDependencyAtAnyDepth() {
        DependencyNode uber = addTo(root, node("uber"));
        DependencyNode nested = addTo(uber, node("nested"));
        addTo(nested, node("lib", exclusion("codec")));

        assertEquals(singletonList("org.example:codec"), exclusionsFor(dependency("lib")));
    }

    @Test
    void shouldReturnNoExclusionsForDependencyWithoutThemOrOutsideOfProject() {
        addTo(root, node("lib"));

        assertEquals(emptyList(), exclusionsFor(dependency("lib")));
        assertEquals(emptyList(), exclusionsFor(dependency("unknown")));
    }

    @Test
    void shouldNotMixVariantsOfTheSameArtifact() {
        addTo(root, node(new DefaultArtifact(GROUP, "lib", "jar", "1"), exclusion("codec")));
        addTo(root, node(new DefaultArtifact(GROUP, "lib", "tests", "jar", "1"), exclusion("text")));

        Dependency testJar = dependency("lib");
        testJar.setType("test-jar");

        assertEquals(singletonList("org.example:codec"), exclusionsFor(dependency("lib")));
        assertEquals(singletonList("org.example:text"), exclusionsFor(testJar));
    }

    @Test
    void shouldIgnoreNodesOmittedByConflictResolution() {
        DependencyNode winner = addTo(root, node("lib", exclusion("codec")));
        DependencyNode omitted = addTo(addTo(root, node("other")), node("lib", exclusion("text")));
        omitted.setData(ConflictResolver.NODE_DATA_WINNER, winner);

        assertEquals(singletonList("org.example:codec"), exclusionsFor(dependency("lib")));
    }

    @Test
    void shouldInheritExclusionsFromPath() {
        DependencyNode top = addTo(root, node("top", exclusion("codec")));
        DependencyNode middle = addTo(top, node("middle"));
        addTo(middle, node("lib", exclusion("text")));

        assertEquals(singletonList("org.example:codec"), exclusionsFor(dependency("middle")));
        assertEquals(asList("org.example:codec", "org.example:text"), exclusionsFor(dependency("lib")));
    }

    @Test
    void shouldNotRepeatExclusionDeclaredAlsoOnPath() {
        addTo(addTo(root, node("top", exclusion("codec"))), node("lib", exclusion("codec")));

        assertEquals(singletonList("org.example:codec"), exclusionsFor(dependency("lib")));
    }

    @Test
    void shouldNotInheritExclusionsFromOtherBranches() {
        addTo(root, node("top", exclusion("codec")));
        addTo(root, node("lib"));

        assertEquals(emptyList(), exclusionsFor(dependency("lib")));
    }

    private DependenciesExclusionResolver resolver() {
        DefaultArtifactTypeRegistry types = new DefaultArtifactTypeRegistry();
        types.add(new DefaultArtifactType("jar"));
        types.add(new DefaultArtifactType("test-jar", "jar", "tests", "java"));
        return new DependenciesExclusionResolver(root, types);
    }

    private List<String> exclusionsFor(Dependency dependency) {
        return resolver().exclusionsFor(dependency).stream()
                .map(e -> e.getGroupId() + ":" + e.getArtifactId())
                .collect(Collectors.toList());
    }

    private static DependencyNode addTo(DependencyNode parent, DependencyNode child) {
        parent.getChildren().add(child);
        return child;
    }

    private static DependencyNode node(String artifactId, Exclusion... exclusions) {
        return node(new DefaultArtifact(GROUP, artifactId, "jar", "1"), exclusions);
    }

    private static DependencyNode node(DefaultArtifact artifact, Exclusion... exclusions) {
        return new DefaultDependencyNode(
                new org.eclipse.aether.graph.Dependency(artifact, "compile", false, asList(exclusions)));
    }

    private static Exclusion exclusion(String artifactId) {
        return new Exclusion(GROUP, artifactId, "*", "*");
    }

    private static Dependency dependency(String artifactId) {
        Dependency dependency = new Dependency();
        dependency.setGroupId(GROUP);
        dependency.setArtifactId(artifactId);
        // differs from the graph, like a base version of a resolved snapshot
        dependency.setVersion("1-SNAPSHOT");
        return dependency;
    }
}
