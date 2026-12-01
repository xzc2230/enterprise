#!/bin/sh
set -eu

awslocal s3api create-bucket \
  --bucket version-platform-dev \
  --region ap-southeast-1 \
  --create-bucket-configuration LocationConstraint=ap-southeast-1 >/dev/null 2>&1 || true

awslocal s3api put-bucket-versioning --bucket version-platform-dev \
  --versioning-configuration Status=Enabled

awslocal s3api put-bucket-cors --bucket version-platform-dev --cors-configuration '{
  "CORSRules": [{
    "AllowedHeaders": ["*"],
    "AllowedMethods": ["GET", "HEAD", "PUT", "POST"],
    "AllowedOrigins": ["http://localhost", "http://localhost:5173"],
    "ExposeHeaders": ["ETag", "x-amz-checksum-sha256"],
    "MaxAgeSeconds": 3600
  }]
}'
