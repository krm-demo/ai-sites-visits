#!/usr/bin/env bash
# Uploads the built jar and updates the stack ai-sites-visits in us-east-1. Run by .github/workflows/build.yml on main;
# the rights come from infra/github.yaml. Needs: target/ai-sites-visits.jar (mvn -B verify), aws.
#
# The stack keeps its other parameters (hosted zone, domain). How the stack is made the first time: README, "Deploy".
set -euo pipefail

REGION=us-east-1
STACK=ai-sites-visits
cd "$(dirname "$0")/.."

ACCOUNT=$(aws sts get-caller-identity --query Account --output text)
BUCKET="ai-sites-visits-artifacts-$ACCOUNT"
JAR=target/ai-sites-visits.jar
SUM=$( (command -v sha256sum >/dev/null && sha256sum "$JAR" || shasum -a 256 "$JAR") | cut -c1-12)  # Linux / macOS
KEY="lambda/ai-sites-visits-$(git rev-parse --short HEAD)-$SUM.jar"

echo "== upload s3://$BUCKET/$KEY"
aws s3 cp "$JAR" "s3://$BUCKET/$KEY" --region "$REGION" --only-show-errors

# The zip has always the same bytes for the same files, so an unchanged program is no change of the stack.
python3 - target/robots.zip src/main/python/robots.py src/main/resources/hosting-networks.txt <<'PY'
import pathlib, sys, zipfile
with zipfile.ZipFile(sys.argv[1], "w", zipfile.ZIP_DEFLATED) as z:
    for name in map(pathlib.Path, sys.argv[2:]):
        entry = zipfile.ZipInfo(name.name, (2026, 1, 1, 0, 0, 0))
        entry.external_attr = 0o644 << 16
        z.writestr(entry, name.read_bytes())
PY
ROBOTS="lambda/robots-$( (command -v sha256sum >/dev/null && sha256sum target/robots.zip || shasum -a 256 target/robots.zip) | cut -c1-12).zip"
echo "== upload s3://$BUCKET/$ROBOTS"
aws s3 cp target/robots.zip "s3://$BUCKET/$ROBOTS" --region "$REGION" --only-show-errors

echo "== update the stack $STACK"
aws cloudformation deploy --region "$REGION" --stack-name "$STACK" \
  --template-file infra/visits-api.yaml --capabilities CAPABILITY_IAM --no-fail-on-empty-changeset \
  --role-arn "arn:aws:iam::$ACCOUNT:role/ai-sites-visits-cloudformation" \
  --parameter-overrides CodeBucket="$BUCKET" CodeKey="$KEY" RobotsKey="$ROBOTS"
