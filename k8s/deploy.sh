#!/usr/bin/env bash
# Brings the local cluster to the state of this folder: creates it if needed, builds, and updates what changed.
# Run it again after a change. Services that did not change keep running.
set -euo pipefail
cd "$(dirname "$0")/.."

kube() { kubectl --context kind-drop -n drop "$@"; }

if ! kind get clusters 2>/dev/null | grep -qx drop; then
  kind create cluster --config "${KIND_CONFIG:-k8s/kind.yaml}" --wait 2m
fi

echo "Building"
# Without this, Docker writes the time into every image, and then every service looks changed.
export BUILDX_NO_DEFAULT_ATTESTATIONS=1
./mvnw -B -q -DskipTests package
services=$(docker compose -f docker-compose.yml config --images | grep '^drop-app-' | sort -u)
docker compose -f docker-compose.yml build -q

# The tag is the ID of the image. A changed service gets a new tag, and only a new tag makes Kubernetes update it.
# shellcheck disable=SC2016
manifests=$(kubectl kustomize k8s)
images=()
for image in $services; do
  tag=$(docker image inspect -f '{{.Id}}' "$image" | cut -d: -f2 | cut -c1-12)
  docker tag "$image" "$image:$tag"
  images+=("$image:$tag")
  manifests=${manifests//"$image:local"/"$image:$tag"}
done
echo "Loading images"
kind load docker-image --name drop "${images[@]}"

echo "Databases, Kafka and Keycloak"
kube apply -f - -l 'part notin (service, simulator)' <<<"$manifests"
for store in $(kube get statefulset,deployment -l part=store -o name); do kube rollout status "$store" --timeout 10m; done

services=$(sed 's/^drop-app-//' <<<"$services")
if ! kube get deployment order-service >/dev/null 2>&1; then
  echo "Services, all at once the first time"
  kube apply -f - <<<"$manifests"
fi
for service in $services; do
  # One after the other. All together, their starts would keep the processors so busy that a few requests fail.
  echo "Service $service"
  kube apply -f - -l "app=$service" <<<"$manifests"
  kube rollout status "deployment/$service" --timeout 10m || {
    echo "The new version of $service does not start. The old one is still running. See why, and take it back:"
    echo "  kubectl --context kind-drop -n drop logs deployment/$service --all-pods --prefix --tail 30"
    echo "  kubectl --context kind-drop -n drop rollout undo deployment/$service"
    exit 1
  }
done
echo "Ready: http://localhost:8080"
