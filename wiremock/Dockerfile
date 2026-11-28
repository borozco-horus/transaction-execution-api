# Copying the mappings with fixed permissions, instead of bind-mounting them, keeps them readable by
# the non-root user whatever the host's file modes or umask.
FROM wiremock/wiremock:3.13.2@sha256:0d4ecb3e4dc8213fd7a4d37d6a78f6e6b553a6d2e15bd51b0999781282ac61b3
COPY --chmod=0444 mappings/*.json /home/wiremock/mappings/
USER 65534:65534
