#!/usr/bin/env bash
# Builds the jar and deploys (or updates) the ai-sites-visits stack in us-east-1.
#
#   scripts/deploy.sh <hosted-zone-id> [domain]
#
# <hosted-zone-id>  Route 53 zone of krm-demo.org (aws route53 list-hosted-zones-by-name --dns-name krm-demo.org)
# [domain]          default visits.krm-demo.org
#
# Uses the current AWS CLI profile (AWS_PROFILE). Needs: java 21, mvn, aws.
set -euo pipefail

ZONE="${1:?usage: scripts/deploy.sh <hosted-zone-id> [domain]}"
DOMAIN="${2:-visits.krm-demo.org}"
REGION=us-east-1
STACK=ai-sites-visits
cd "$(dirname "$0")/.."

ACCOUNT=$(aws sts get-caller-identity --query Account --output text)
BUCKET="ai-sites-visits-artifacts-$ACCOUNT"

echo "== build"
mvn -B -q package
JAR=target/ai-sites-visits.jar
SUM=$( (command -v sha256sum >/dev/null && sha256sum "$JAR" || shasum -a 256 "$JAR") | cut -c1-12)  # Linux / macOS
KEY="lambda/ai-sites-visits-$(git rev-parse --short HEAD)-$SUM.jar"

echo "== upload s3://$BUCKET/$KEY"
if ! aws s3api head-bucket --bucket "$BUCKET" 2>/dev/null; then
  aws s3api create-bucket --bucket "$BUCKET" --region "$REGION"
  aws s3api put-public-access-block --bucket "$BUCKET" --public-access-block-configuration \
    BlockPublicAcls=true,IgnorePublicAcls=true,BlockPublicPolicy=true,RestrictPublicBuckets=true
fi
aws s3 cp "$JAR" "s3://$BUCKET/$KEY" --region "$REGION"

echo "== deploy stack $STACK (the first run waits for the certificate and CloudFront: ~10 min)"
aws cloudformation deploy --region "$REGION" --stack-name "$STACK" \
  --template-file infra/visits-api.yaml --capabilities CAPABILITY_IAM \
  --parameter-overrides HostedZoneId="$ZONE" DomainName="$DOMAIN" CodeBucket="$BUCKET" CodeKey="$KEY"

aws cloudformation describe-stacks --region "$REGION" --stack-name "$STACK" \
  --query 'Stacks[0].Outputs[].[OutputKey,OutputValue]' --output table
