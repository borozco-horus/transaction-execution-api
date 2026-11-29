# Records docs/demo.gif with charmbracelet/vhs: the start-up only, in real time. The commands in the GIF really run.
#
# The vhs image has no curl or Docker CLI, so they are added (buildx too: the compose builds need BuildKit) on top of the pinned release:
#
#   docker build -t txapi-vhs - <<'EOF'
#   FROM docker:29.9.2-cli AS dockercli
#   FROM ghcr.io/charmbracelet/vhs:v0.10.0@sha256:e88ed3faa06183a197fd44ded83e706098d9e4038b72da94bcdb9cb9b67e3527
#   RUN sed -i 's/stable/bookworm/g' /etc/apt/sources.list.d/debian.sources \
#    && apt-get update && apt-get install -y --no-install-recommends curl jq && rm -rf /var/lib/apt/lists/*
#   COPY --from=dockercli /usr/local/bin/docker /usr/local/bin/docker
#   COPY --from=dockercli /usr/local/libexec/docker/cli-plugins/docker-compose /usr/local/libexec/docker/cli-plugins/docker-compose
#   COPY --from=dockercli /usr/local/libexec/docker/cli-plugins/docker-buildx /usr/local/libexec/docker/cli-plugins/docker-buildx
#   EOF
#
# From the root of a fresh clone (no .env, the default ports 8080, 8081, 8089 and 5432 free, no stack
# running) on a Linux host with the native Docker engine:
#
#   docker run --rm --network host -v /var/run/docker.sock:/var/run/docker.sock \
#     -v "$PWD:$PWD" -w "$PWD" -u "$(id -u):$(id -g)" --group-add "$(stat -c %g /var/run/docker.sock)" \
#     -e HOME=/tmp txapi-vhs docs/demo.tape
#
# The repository is mounted at its own path so Compose uses the same project name as on the host.

Output docs/demo.gif

Set Shell bash
Set FontSize 14
Set Width 1200
Set Height 520
Set Padding 16
Set Framerate 12
Set TypingSpeed 5ms

Hide
Type "export PS1='$ '; clear"
Enter
Show

Type "docker compose up -d --build --wait"
Enter
Wait@300s /^\$$/
Sleep 500ms

Type "curl -s -w '\n' localhost:8080/actuator/health"
Enter
Wait /^\$$/
Sleep 500ms

Type "# Swagger UI: http://localhost:8081 (full flow: docs/demo.md)"
Enter
Sleep 4s
