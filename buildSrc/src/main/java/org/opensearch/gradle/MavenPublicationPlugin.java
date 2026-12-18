/*
 * SPDX-License-Identifier: Apache-2.0
 *
 * The OpenSearch Contributors require contributions made to
 * this file be licensed under the Apache-2.0 license or a
 * compatible open source license.
 */
package org.opensearch.gradle;

import org.gradle.api.Plugin;
import org.gradle.api.Project;
import org.gradle.api.component.SoftwareComponent;
import org.gradle.api.publish.PublishingExtension;
import org.gradle.api.publish.maven.MavenPublication;
import org.gradle.api.publish.maven.plugins.MavenPublishPlugin;

/** Shared Maven publication for OpenSearch projects and external plugins. */
public class MavenPublicationPlugin implements Plugin<Project> {
    @Override
    public void apply(Project project) {
        project.getPluginManager().apply(MavenPublishPlugin.class);
        var publications = project.getExtensions().getByType(PublishingExtension.class).getPublications();
        // The publication name is part of the task names used by release scripts and downstream plugins.
        MavenPublication publication = publications.maybeCreate("nebula", MavenPublication.class);
        // A WAR project also applies Java. Select its final component after all plugins have been applied.
        project.afterEvaluate(p -> {
            for (String name : new String[] { "web", "javaPlatform", "java" }) {
                SoftwareComponent component = p.getComponents().findByName(name);
                if (component != null) {
                    publication.from(component);
                    return;
                }
            }
            // Artifact-only publications such as the integration test ZIP have no component.
        });
    }
}
