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
import groovy.xml.XmlParser

// artifactId of each dependency mapped to artifactIds it excludes
def exclusions = { module ->
    def pom = new XmlParser(false, false).parse(new File(basedir, "$module/dependency-reduced-pom.xml"))
    pom.dependencies.dependency.collectEntries { dependency ->
        [dependency.artifactId.text(), dependency.exclusions.exclusion.collect { it.artifactId.text() }]
    }
}

assert exclusions('promoted') == [
    'lib-1' : ['lib-1-extra'],
    'lib-2' : ['*'],
    'nested': [],
    'lib-3' : ['lib-3-extra'],
    'path'  : ['lib-4-extra'],
    'lib-4' : ['lib-4-extra']
]

assert exclusions('not-promoted') == [
    'lib-1': ['lib-1-extra'],
    'lib-2': ['*'],
    'path' : ['lib-4-extra']
]
