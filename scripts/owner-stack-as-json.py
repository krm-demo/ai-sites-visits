#!/usr/bin/env python3
"""The parts of infra/github.yaml as plain JSON, with every reference resolved: {policy, stack_role, role, topic_policy}.

For the one who has the rights but no working CloudFormation (it answers "The security token included in the request is
invalid" to some temporary credentials): the same role, limit and topic can then be made with IAM and SNS directly.
"""
import json
import pathlib
import re
import sys

import yaml

ACCOUNT = sys.argv[1]
template = pathlib.Path(__file__).parents[1] / "infra/github.yaml"


class Loader(yaml.SafeLoader):
    pass


Loader.add_multi_constructor("!", lambda loader, tag, node: {tag: loader.construct_scalar(node)})
doc = yaml.load(template.read_text(), Loader)
names = {"AWS::AccountId": ACCOUNT, "LambdaLimit": f"arn:aws:iam::{ACCOUNT}:policy/ai-sites-visits-lambda-limit",
         "Alarms": f"arn:aws:sns:us-east-1:{ACCOUNT}:ai-sites-visits-alarms",
         "StackRole.Arn": f"arn:aws:iam::{ACCOUNT}:role/ai-sites-visits-cloudformation",
         **{k: p["Default"] for k, p in doc["Parameters"].items() if "Default" in p}}


def resolve(x):
    if isinstance(x, list):
        return [resolve(i) for i in x]
    if not isinstance(x, dict):
        return x
    if len(x) == 1 and next(iter(x)) in ("Sub", "Ref", "GetAtt"):
        (tag, value), = x.items()
        return re.sub(r"\$\{([^}]+)\}", lambda m: names[m[1]], value) if tag == "Sub" else names[value]
    return {k: resolve(v) for k, v in x.items()}


print(json.dumps({name: resolve(r["Properties"]) if name != "Alarms" else {"TopicName": r["Properties"]["TopicName"]}
                  for name, r in doc["Resources"].items()}))
