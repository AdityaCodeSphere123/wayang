#!/usr/bin/env bash

# Licensed to the Apache Software Foundation (ASF) under one or more
# contributor license agreements. See the NOTICE file distributed with
# this work for additional information regarding copyright ownership.
# The ASF licenses this file to You under the Apache License, Version 2.0
# (the "License"); you may not use this file except in compliance with
# the License. You may obtain a copy of the License at
#
#     http://www.apache.org/licenses/LICENSE-2.0
#
# Unless required by applicable law or agreed to in writing, software
# distributed under the License is distributed on an "AS IS" BASIS,
# WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
# See the License for the specific language governing permissions and
# limitations under the License.

source "$(dirname "$0")/common.sh"

require_command kubectl
if [[ "${WAYANG_CROSS_NODE:-0}" == 1 ]]; then
    require_command python3
    [[ "$(kubectl config current-context)" == "${PROFILE}" ]] || {
        printf '%s\n' "Select the ${PROFILE} context before submitting." >&2
        exit 1
    }
fi

kubectl delete job spark-join-submit --namespace "${NAMESPACE}" --ignore-not-found
kubectl delete pod \
    --namespace "${NAMESPACE}" \
    --selector 'spark-app-name=spark-join-smoke' \
    --ignore-not-found
manifest="${SETUP_DIR}/kubernetes/submitter-job.yaml"
if [[ "${WAYANG_CROSS_NODE:-0}" == 1 ]]; then
    kubectl --context "${PROFILE}" create configmap spark-cross-node-template \
        --namespace "${NAMESPACE}" \
        --from-file=executor.yaml="${SETUP_DIR}/kubernetes/cross-node-executor.yaml" \
        --dry-run=client -o yaml | kubectl --context "${PROFILE}" apply -f -
    kubectl --context "${PROFILE}" patch --local -f "${manifest}" --type=json -o yaml --patch '[
      {"op":"add","path":"/spec/template/spec/volumes","value":[{"name":"executor-template","configMap":{"name":"spark-cross-node-template"}}]},
      {"op":"add","path":"/spec/template/spec/containers/0/volumeMounts","value":[{"name":"executor-template","mountPath":"/etc/spark-cross-node","readOnly":true}]}
    ]' -o json | python3 "${SETUP_DIR}/bin/cross-node-submit.py" | kubectl --context "${PROFILE}" apply -f -
else
    kubectl apply -f "${manifest}"
fi

printf '%s\n' "Submitted Spark Join smoke test."
printf '%s\n' "Watch it with: kubectl get pods -n ${NAMESPACE} -w"
