/*
 * JBoss, Home of Professional Open Source.
 * Copyright 2023 Red Hat, Inc., and individual contributors
 * as indicated by the @author tags.
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 *
 * http://www.apache.org/licenses/LICENSE-2.0
 *
 * Unless required by applicable law or agreed to in writing, software
 * distributed under the License is distributed on an "AS IS" BASIS,
 * WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 * See the License for the specific language governing permissions and
 * limitations under the License.
 */
package org.jboss.sbomer.service.feature.sbom.features.generator.rpm.controller;

import java.text.ParseException;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;

import org.eclipse.microprofile.config.inject.ConfigProperty;
import org.jboss.sbomer.core.errors.ApplicationException;
import org.jboss.sbomer.core.features.sbom.Constants;
import org.jboss.sbomer.core.features.sbom.config.BrewRPMConfig;
import org.jboss.sbomer.core.features.sbom.enums.GenerationRequestType;
import org.jboss.sbomer.core.features.sbom.utils.MDCUtils;
import org.jboss.sbomer.service.feature.sbom.k8s.model.GenerationRequest;
import org.jboss.sbomer.service.feature.sbom.k8s.model.SbomGenerationPhase;
import org.jboss.sbomer.service.feature.sbom.k8s.resources.Labels;

import io.fabric8.kubernetes.api.model.Duration;
import io.fabric8.kubernetes.api.model.OwnerReferenceBuilder;
import io.fabric8.kubernetes.api.model.PersistentVolumeClaimVolumeSourceBuilder;
import io.fabric8.kubernetes.api.model.Quantity;
import io.fabric8.kubernetes.api.model.ResourceRequirements;
import io.fabric8.kubernetes.api.model.ResourceRequirementsBuilder;
import io.fabric8.kubernetes.client.KubernetesClient;
import io.fabric8.tekton.v1beta1.Param;
import io.fabric8.tekton.v1beta1.ParamBuilder;
import io.fabric8.tekton.v1beta1.ParamValue;
import io.fabric8.tekton.v1beta1.TaskRefBuilder;
import io.fabric8.tekton.v1beta1.TaskRun;
import io.fabric8.tekton.v1beta1.TaskRunBuilder;
import io.fabric8.tekton.v1beta1.WorkspaceBindingBuilder;
import io.javaoperatorsdk.operator.api.reconciler.Context;
import io.javaoperatorsdk.operator.processing.dependent.kubernetes.CRUDNoGCKubernetesDependentResource;
import io.javaoperatorsdk.operator.processing.dependent.kubernetes.KubernetesDependent;
import jakarta.inject.Inject;
import lombok.extern.slf4j.Slf4j;

@KubernetesDependent
@Slf4j
public class TaskRunBrewRPMGenerateDependentResource
        extends CRUDNoGCKubernetesDependentResource<TaskRun, GenerationRequest> {

    public static final String ANNOTATION_ADVISORY = "sbomer.jboss.org/errata-advisory";
    public static final String ANNOTATION_PRODUCT_VERSION = "sbomer.jboss.org/errata-product-version";
    public static final String ANNOTATION_ADVISORY_ID = "sbomer.jboss.org/errata-advisory-id";
    public static final String ANNOTATION_PRODUCT_VERSION_ID = "sbomer.jboss.org/errata-product-version-id";
    public static final String ANNOTATION_BUILD_ID = "sbomer.jboss.org/brew-build-id";
    public static final String ANNOTATION_BUILD_NVR = "sbomer.jboss.org/brew-build-nvr";

    public static final String PARAM_BREW_BUILD_ID = "build-id";
    public static final String PARAM_CBOM = "cbom";
    public static final String PARAM_CBOM_TIMEOUT = "cbom-timeout";

    public static final String TASK_SUFFIX = "-generator-brew-rpm";
    public static final String SA_SUFFIX = "-sa";

    /**
     * Timeout of the TaskRun for every build except the ones needing a heavy CBOM scan.
     */
    public static final String DEFAULT_TIMEOUT = "6h";

    @ConfigProperty(name = "SBOMER_RELEASE", defaultValue = "sbomer")
    protected String release;

    /**
     * Timeout of the TaskRun for builds needing a heavy CBOM scan. Needs to be longer than
     * {@link Constants#HEAVY_CBOM_TIMEOUT} so that the generator can report the CBOM timeout itself instead of being
     * killed by Tekton.
     */
    @ConfigProperty(name = "sbomer.generator.brew-rpm.tekton.heavy-cbom.timeout", defaultValue = "13h")
    String heavyCbomTimeout;

    @ConfigProperty(name = "sbomer.generator.brew-rpm.tekton.heavy-cbom.resources.requests.cpu", defaultValue = "4")
    String heavyCbomCpuRequest;

    @ConfigProperty(
            name = "sbomer.generator.brew-rpm.tekton.heavy-cbom.resources.requests.memory",
            defaultValue = "8Gi")
    String heavyCbomMemoryRequest;

    @ConfigProperty(name = "sbomer.generator.brew-rpm.tekton.heavy-cbom.resources.limits.cpu", defaultValue = "16")
    String heavyCbomCpuLimit;

    @ConfigProperty(name = "sbomer.generator.brew-rpm.tekton.heavy-cbom.resources.limits.memory", defaultValue = "16Gi")
    String heavyCbomMemoryLimit;

    @Inject
    KubernetesClient client;

    TaskRunBrewRPMGenerateDependentResource() {
        super(TaskRun.class);
    }

    public TaskRunBrewRPMGenerateDependentResource(Class<TaskRun> resourceType) {
        super(resourceType);
    }

    @Override
    protected TaskRun desired(GenerationRequest generationRequest, Context<GenerationRequest> context) {

        MDCUtils.removeOtelContext();
        MDCUtils.addOtelContext(generationRequest.getMDCOtel());

        log.debug(
                "Preparing dependent resource for the '{}' phase related to '{}' GenerationRequest",
                SbomGenerationPhase.GENERATE,
                generationRequest.getMetadata().getName());
        Map<String, String> labels = Labels.defaultLabelsToMap(GenerationRequestType.BREW_RPM);

        labels.put(Labels.LABEL_PHASE, SbomGenerationPhase.GENERATE.name().toLowerCase());
        labels.put(Labels.LABEL_GENERATION_REQUEST_ID, generationRequest.getId());
        labels.put(Labels.LABEL_OTEL_TRACE_ID, generationRequest.getTraceId());
        labels.put(Labels.LABEL_OTEL_SPAN_ID, generationRequest.getSpanId());
        labels.put(Labels.LABEL_OTEL_TRACEPARENT, generationRequest.getTraceParent());

        BrewRPMConfig config = generationRequest.getConfig(BrewRPMConfig.class);

        // Scanning packages such as the kernel for cryptographic assets takes hours and a lot of memory, these
        // builds get a bigger pod and a longer timeout instead of the defaults.
        boolean heavyCbom = Boolean.TRUE.equals(config.getCbom()) && config.getBrewBuildNVR() != null
                && config.getBrewBuildNVR().startsWith(Constants.HEAVY_CBOM_NVR_PREFIX);

        Duration timeout = parseTimeout(heavyCbom ? heavyCbomTimeout : DEFAULT_TIMEOUT);

        Map<String, String> annotations = Map.of(
                ANNOTATION_ADVISORY_ID,
                String.valueOf(config.getAdvisoryId()),
                ANNOTATION_ADVISORY,
                config.getAdvisory(),
                ANNOTATION_BUILD_ID,
                String.valueOf(config.getBrewBuildId()),
                ANNOTATION_BUILD_NVR,
                config.getBrewBuildNVR());

        // Build params list
        List<Param> allParams = new ArrayList<>();
        allParams.add(
                new ParamBuilder().withName(PARAM_BREW_BUILD_ID)
                        .withValue(new ParamValue(String.valueOf(config.getBrewBuildId())))
                        .build());

        // Add CBOM params if specified
        if (config.getCbom() != null) {
            allParams.add(
                    new ParamBuilder().withName(PARAM_CBOM)
                            .withValue(new ParamValue(String.valueOf(config.getCbom())))
                            .build());

            if (config.getCbomTimeout() != null && !config.getCbomTimeout().isBlank()) {
                allParams.add(
                        new ParamBuilder().withName(PARAM_CBOM_TIMEOUT)
                                .withValue(new ParamValue(config.getCbomTimeout()))
                                .build());
            }
        }

        TaskRun taskRun = new TaskRunBuilder().withNewMetadata()
                .withNamespace(generationRequest.getMetadata().getNamespace())
                .withAnnotations(annotations)
                .withLabels(labels)
                .withName(generationRequest.dependentResourceName(SbomGenerationPhase.GENERATE))
                .withOwnerReferences(
                        new OwnerReferenceBuilder().withKind(generationRequest.getKind())
                                .withName(generationRequest.getMetadata().getName())
                                .withApiVersion(generationRequest.getApiVersion())
                                .withUid(generationRequest.getMetadata().getUid())
                                .build())
                .endMetadata()
                .withNewSpec()
                .withServiceAccountName(release + SA_SUFFIX)
                .withTimeout(timeout)
                .withParams(allParams)
                .withTaskRef(new TaskRefBuilder().withName(release + TASK_SUFFIX).build())

                .withWorkspaces(
                        new WorkspaceBindingBuilder().withSubPath(generationRequest.getMetadata().getName())
                                .withName("data")
                                .withPersistentVolumeClaim(
                                        new PersistentVolumeClaimVolumeSourceBuilder().withClaimName(release + "-sboms")
                                                .build())
                                .build())
                .endSpec()
                .build();

        if (heavyCbom) {
            ResourceRequirements computeResources = heavyCbomComputeResources();

            log.info(
                    "Assigning dedicated compute resources {} and timeout '{}' to the CBOM scan of NVR '{}'",
                    computeResources,
                    heavyCbomTimeout,
                    config.getBrewBuildNVR());

            taskRun.getSpec().setComputeResources(computeResources);
        }

        return taskRun;
    }

    /**
     * Compute resources assigned to TaskRuns running a heavy CBOM scan.
     *
     * @return the configured requests and limits
     */
    private ResourceRequirements heavyCbomComputeResources() {
        return new ResourceRequirementsBuilder().withRequests(
                Map.of("cpu", Quantity.parse(heavyCbomCpuRequest), "memory", Quantity.parse(heavyCbomMemoryRequest)))
                .withLimits(
                        Map.of(
                                "cpu",
                                Quantity.parse(heavyCbomCpuLimit),
                                "memory",
                                Quantity.parse(heavyCbomMemoryLimit)))
                .build();
    }

    private Duration parseTimeout(String timeout) {
        try {
            return Duration.parse(timeout);
        } catch (ParseException e) {
            throw new ApplicationException("Cannot set timeout to '{}'", timeout, e);
        }
    }
}
