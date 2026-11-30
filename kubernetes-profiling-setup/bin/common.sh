#!/usr/bin/env bash

# Licensed to the Apache Software Foundation (ASF) under one or more
# contributor license agreements. See the NOTICE file distributed with
# this work for additional information regarding copyright ownership.
# The ASF licenses this file to You under the Apache License, Version 2.0.

set -euo pipefail

SETUP_DIR="$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)"
REPOSITORY_ROOT="$(cd "${SETUP_DIR}/.." && pwd)"
NAMESPACE="wayang-profiling"
PROFILE="${WAYANG_MINIKUBE_PROFILE:-wayang-profiling}"
DUCKDB_IMAGE="${WAYANG_DUCKDB_IMAGE:-wayang/duckdb-kubernetes-smoke:1.5.5.1}"
PRESTO_IMAGE="${WAYANG_PRESTO_IMAGE:-prestodb/presto:0.299}"
PRESTO_CLIENT_IMAGE="${WAYANG_PRESTO_CLIENT_IMAGE:-wayang/presto-kubernetes-smoke:1.5.5.1}"
TRINO_IMAGE="${WAYANG_TRINO_IMAGE:-trinodb/trino:484}"
TRINO_CLIENT_IMAGE="${WAYANG_TRINO_CLIENT_IMAGE:-wayang/trino-kubernetes-smoke:1.5.5.1}"

require_command() {
    if ! command -v "$1" >/dev/null 2>&1; then
        printf '%s\n' "Required command not found: $1" >&2
        return 1
    fi
}

require_cross_node_context() {
    if [[ "${WAYANG_CROSS_NODE:-0}" == 1 && "$(kubectl config current-context)" != "${PROFILE}" ]]; then
        printf '%s\n' "Select the ${PROFILE} context before running the cross-node test." >&2
        return 1
    fi
}

spread_engine_pods() {
    [[ "${WAYANG_CROSS_NODE:-0}" == 1 ]] || return 0
    local engine="$1"
    local role
    for role in coordinator worker; do
        kubectl --context "${PROFILE}" patch "deployment/${engine}-${role}" \
            --namespace "${NAMESPACE}" --type merge --patch "{
              \"spec\": {
                \"strategy\": {\"type\": \"Recreate\", \"rollingUpdate\": null},
                \"template\": {\"spec\": {\"affinity\": {\"podAntiAffinity\": {
                  \"requiredDuringSchedulingIgnoredDuringExecution\": [{
                    \"labelSelector\": {\"matchLabels\": {\"app\": \"${engine}\"}},
                    \"topologyKey\": \"kubernetes.io/hostname\"
                  }]
                }}}}
              }
            }"
    done
}

find_minikube() {
    if command -v minikube >/dev/null 2>&1; then
        command -v minikube
    elif [[ -x "${SETUP_DIR}/.tools/minikube" ]]; then
        printf '%s\n' "${SETUP_DIR}/.tools/minikube"
    elif [[ -x "${REPOSITORY_ROOT}/spark-kubernetes-setup/.tools/minikube" ]]; then
        printf '%s\n' "${REPOSITORY_ROOT}/spark-kubernetes-setup/.tools/minikube"
    else
        printf '%s\n' "minikube was not found." >&2
        return 1
    fi
}
