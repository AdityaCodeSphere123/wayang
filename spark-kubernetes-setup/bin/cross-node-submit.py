# Licensed to the Apache Software Foundation (ASF) under one or more
# contributor license agreements. See the NOTICE file distributed with
# this work for additional information regarding copyright ownership.
# The ASF licenses this file to You under the Apache License, Version 2.0.

import json
import sys

job = json.load(sys.stdin)
args = job["spec"]["template"]["spec"]["containers"][0]["args"]
args[args.index("spark.executor.instances=3")] = "spark.executor.instances=2"
application = next(index for index, arg in enumerate(args) if arg.startswith("local:///"))
args[application:application] = [
    "--conf", "spark.kubernetes.executor.podTemplateFile=/etc/spark-cross-node/executor.yaml",
    "--conf", "spark.kubernetes.executor.deleteOnTermination=false",
    "--conf", "spark.scheduler.minRegisteredResourcesRatio=1.0",
]
json.dump(job, sys.stdout)
