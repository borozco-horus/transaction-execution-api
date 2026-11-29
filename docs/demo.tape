# Records docs/demo.gif with charmbracelet/vhs. The commands in the GIF really run.
#
# The vhs image has no curl, jq or Docker CLI, so they are added on top of the pinned release:
#
#   docker build -t txapi-vhs - <<'EOF'
#   FROM docker:29.9.2-cli AS dockercli
#   FROM ghcr.io/charmbracelet/vhs:v0.10.0@sha256:e88ed3faa06183a197fd44ded83e706098d9e4038b72da94bcdb9cb9b67e3527
#   RUN sed -i 's/stable/bookworm/g' /etc/apt/sources.list.d/debian.sources \
#    && apt-get update && apt-get install -y --no-install-recommends curl jq && rm -rf /var/lib/apt/lists/*
#   COPY --from=dockercli /usr/local/bin/docker /usr/local/bin/docker
#   COPY --from=dockercli /usr/local/libexec/docker/cli-plugins/docker-compose /usr/local/libexec/docker/cli-plugins/docker-compose
#   EOF
#
# With the stack stopped and its images built (docker compose --env-file .env.example build), from the
# repository root on a Linux host with the native Docker engine:
#
#   docker run --rm --network host -v /var/run/docker.sock:/var/run/docker.sock \
#     -v "$PWD:$PWD" -w "$PWD" -u "$(id -u):$(id -g)" --group-add "$(stat -c %g /var/run/docker.sock)" \
#     -e HOME=/tmp txapi-vhs docs/demo.tape
#
# The repository is mounted at its own path so Compose uses the same project name as on the host.
# --env-file .env.example uses the placeholder values that `cp .env.example .env` would copy.

Output docs/demo.gif

Set Shell bash
Set FontSize 14
Set Width 1200
Set Height 640
Set Padding 16
Set Framerate 12
Set TypingSpeed 5ms

Hide
Type "export PS1='$ '; clear"
Enter
Show

Type "export APP_PORT=18080   # 8080 is taken on the recording machine"
Enter
Type "docker compose --env-file .env.example up -d --wait"
Enter
Wait@60s /^\$$/
Sleep 500ms

Type `URL=localhost:18080/transactions; H='Content-Type: application/json'; KEY=demo-$(date +%s)`
Enter
Type `curl -s -w '\n%{http_code}\n' $URL -H "$H" -H "Idempotency-Key: $KEY" -d '{"accountId":"acc-123456","type":"DEBIT","amount":75.00,"currency":"MXN"}'`
Enter
Wait /^\$$/
Sleep 500ms

Type "# same key, same content (75 = 75.00): replayed, no provider call"
Enter
Type `curl -s -w '\n%{http_code}\n' $URL -H "$H" -H "Idempotency-Key: $KEY" -d '{"accountId":"acc-123456","type":"DEBIT","amount":75,"currency":"MXN"}'`
Enter
Wait /^\$$/
Sleep 500ms

Type "# same key, different amount"
Enter
Type `curl -s -w '\n%{http_code}\n' $URL -H "$H" -H "Idempotency-Key: $KEY" -d '{"accountId":"acc-123456","type":"DEBIT","amount":80.00,"currency":"MXN"}'`
Enter
Wait /^\$$/
Sleep 500ms

Type "# the mock answers after 7 s, the response timeout is 5 s"
Enter
Type `curl -s -w '\n%{http_code}\n' $URL -H "$H" -d '{"accountId":"acc-slow","type":"CREDIT","amount":100.00,"currency":"MXN"}'`
Enter
Wait@15s /^\$$/
Sleep 4s
