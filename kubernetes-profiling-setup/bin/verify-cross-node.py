# Licensed to the Apache Software Foundation (ASF) under one or more
# contributor license agreements. See the NOTICE file distributed with
# this work for additional information regarding copyright ownership.
# The ASF licenses this file to You under the Apache License, Version 2.0.

import json
import sys


def spark_exchange(pods, event_log):
    nodes = {
        pod["metadata"]["labels"]["spark-exec-id"]: pod["spec"]["nodeName"]
        for pod in pods
    }
    writers = set()
    remote_by_stage = {}
    with open(event_log, encoding="utf-8") as events:
        for line in events:
            event = json.loads(line)
            if (event.get("Event") != "SparkListenerTaskEnd"
                    or event.get("Task End Reason", {}).get("Reason") != "Success"):
                continue
            executor = event["Task Info"]["Executor ID"]
            metrics = event.get("Task Metrics", {})
            if metrics.get("Shuffle Write Metrics", {}).get("Shuffle Bytes Written", 0):
                writers.add(executor)
            remote_bytes = metrics.get("Shuffle Read Metrics", {}).get("Remote Bytes Read", 0)
            if remote_bytes:
                stage = event["Stage ID"]
                remote_by_stage[stage] = remote_by_stage.get(stage, 0) + remote_bytes
                if executor not in nodes:
                    raise SystemExit(f"Missing placement for shuffle reader {executor}.")
    if len(pods) != 2 or len(nodes) != 2 or writers != set(nodes) or not remote_by_stage:
        raise SystemExit("Expected two shuffle-writing executors and positive remote shuffle reads.")
    return {"executor_nodes": nodes, "remote_shuffle_bytes_by_stage": remote_by_stage}


def sql_placement(pods, worker_count):
    roles = [pod["metadata"]["labels"]["component"] for pod in pods]
    if sorted(roles) != ["coordinator"] + ["worker"] * worker_count or worker_count < 1:
        raise SystemExit("The expected coordinator and workers were not present.")
    for pod in pods:
        if (pod["metadata"].get("deletionTimestamp")
                or not any(condition["type"] == "Ready" and condition["status"] == "True"
                           for condition in pod["status"].get("conditions", []))
                or any(status["restartCount"] for status in pod["status"]["containerStatuses"])):
            raise SystemExit("An engine Pod was not ready or restarted during the run.")
    return {"worker_count": worker_count}


def main():
    platform, pod_file, evidence = sys.argv[1:]
    with open(pod_file, encoding="utf-8") as source:
        pods = json.load(source)["items"]
    placement = {pod["metadata"]["name"]: pod["spec"].get("nodeName") for pod in pods}
    nodes = set(placement.values())
    if not all(nodes) or len(nodes) < 2 or len(nodes) != len(pods):
        raise SystemExit(f"Expected Pods on distinct Kubernetes nodes: {placement}")
    result = spark_exchange(pods, evidence) if platform == "spark" else sql_placement(pods, int(evidence))
    result.update(platform=platform, pod_nodes=placement)
    print(json.dumps(result, indent=2, sort_keys=True))


if __name__ == "__main__":
    main()
