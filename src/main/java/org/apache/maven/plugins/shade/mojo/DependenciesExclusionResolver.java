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

import java.util.Collection;
import java.util.Collections;
import java.util.HashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.stream.Collectors;

import org.apache.maven.RepositoryUtils;
import org.apache.maven.model.Dependency;
import org.eclipse.aether.artifact.ArtifactTypeRegistry;
import org.eclipse.aether.graph.DependencyNode;
import org.eclipse.aether.graph.Exclusion;
import org.eclipse.aether.util.artifact.ArtifactIdUtils;
import org.eclipse.aether.util.graph.transformer.ConflictResolver;

/**
 * Knows which exclusions applied to a dependency in the original project, before its transitive dependencies were
 * promoted to direct ones. An exclusion can come from:
 * <ol>
 * <li>our {@code pom.xml}: A is our dependency, and we declare the exclusion on A,</li>
 * <li>the POM of a dependency: A depends on B, and declares the exclusion on B,</li>
 * <li>the path to a dependency: A depends on B, and an exclusion declared on A applies to dependencies of B too.</li>
 * </ol>
 * Exclusions from {@code dependencyManagement} are already merged into the first two by the dependency graph.
 */
class DependenciesExclusionResolver {

    private final ArtifactTypeRegistry artifactTypes;

    private final Map<String, Collection<Exclusion>> exclusionsByVersionlessId = new HashMap<>();

    DependenciesExclusionResolver(DependencyNode originalRoot, ArtifactTypeRegistry artifactTypes) {
        this.artifactTypes = artifactTypes;
        collectFromChildren(originalRoot, Collections.emptySet());
    }

    /**
     * Returns all exclusions which a promoted dependency has to declare to keep the dependencies it had originally.
     */
    List<org.apache.maven.model.Exclusion> exclusionsFor(Dependency promoted) {
        String id = ArtifactIdUtils.toVersionlessId(
                RepositoryUtils.toDependency(promoted, artifactTypes).getArtifact());
        return exclusionsByVersionlessId.getOrDefault(id, Collections.emptySet()).stream()
                .map(DependenciesExclusionResolver::toModelExclusion)
                .collect(Collectors.toList());
    }

    private void collectFromChildren(DependencyNode parent, Collection<Exclusion> fromPath) {
        for (DependencyNode node : parent.getChildren()) {
            if (node.getData().containsKey(ConflictResolver.NODE_DATA_WINNER)) {
                // omitted in favour of another node, so its exclusions were not used
                continue;
            }
            Set<Exclusion> exclusions = new LinkedHashSet<>(fromPath);
            exclusions.addAll(node.getDependency().getExclusions());

            exclusionsByVersionlessId.put(ArtifactIdUtils.toVersionlessId(node.getArtifact()), exclusions);
            collectFromChildren(node, exclusions);
        }
    }

    private static org.apache.maven.model.Exclusion toModelExclusion(Exclusion exclusion) {
        org.apache.maven.model.Exclusion modelExclusion = new org.apache.maven.model.Exclusion();
        modelExclusion.setGroupId(exclusion.getGroupId());
        modelExclusion.setArtifactId(exclusion.getArtifactId());
        return modelExclusion;
    }
}
