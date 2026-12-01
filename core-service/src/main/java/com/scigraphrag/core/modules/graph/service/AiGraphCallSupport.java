package com.scigraphrag.core.modules.graph.service;

import com.scigraphrag.core.common.api.ErrorCode;
import com.scigraphrag.core.common.exception.ApiException;
import com.scigraphrag.core.integration.ai.config.AiApiClientException;
import feign.FeignException;
import feign.RetryableException;
import org.springframework.http.HttpStatus;

final class AiGraphCallSupport {
    private AiGraphCallSupport() {}

    static ApiException map(RuntimeException failure) {
        if (failure instanceof AiApiClientException rejected) {
            if ("GRAPH_EMBEDDING_INCOMPATIBLE".equals(rejected.errorCode())) {
                return new ApiException(
                        HttpStatus.UNPROCESSABLE_ENTITY,
                        ErrorCode.GRAPH_EMBEDDING_INCOMPATIBLE,
                        "The active graph uses a different embedding model or vector size");
            }
            if ("AI_MODEL_PROVIDER_UNAVAILABLE".equals(rejected.errorCode())) {
                return new ApiException(
                        HttpStatus.SERVICE_UNAVAILABLE,
                        ErrorCode.AI_MODEL_PROVIDER_UNAVAILABLE,
                        "The configured AI model provider is unavailable");
            }
            if (rejected.status() == 404) {
                return new ApiException(
                        HttpStatus.NOT_FOUND,
                        ErrorCode.RESOURCE_NOT_FOUND,
                        "AI graph resource was not found");
            }
            if (rejected.status() == 409) {
                return new ApiException(
                        HttpStatus.CONFLICT,
                        ErrorCode.BUILD_VERSION_CONFLICT,
                        "AI graph build is incompatible with the active build");
            }
            if (rejected.status() == 400 || rejected.status() == 422) {
                return new ApiException(
                        HttpStatus.UNPROCESSABLE_ENTITY,
                        ErrorCode.VALIDATION_ERROR,
                        "AI graph request was rejected");
            }
        }
        if (failure instanceof RetryableException) {
            return new ApiException(
                    HttpStatus.SERVICE_UNAVAILABLE,
                    ErrorCode.AI_TIMEOUT,
                    "AI graph operation timed out");
        }
        if (failure instanceof FeignException || failure instanceof AiApiClientException) {
            return new ApiException(
                    HttpStatus.SERVICE_UNAVAILABLE,
                    ErrorCode.AI_SERVICE_UNAVAILABLE,
                    "AI graph service is unavailable");
        }
        return new ApiException(
                HttpStatus.SERVICE_UNAVAILABLE,
                ErrorCode.AI_SERVICE_UNAVAILABLE,
                "AI graph service could not complete the operation");
    }
}
