FROM node:26-bookworm-slim AS web_build
WORKDIR /app/web
RUN npm install --global pnpm@9.15.9
COPY web/package.json web/pnpm-lock.yaml ./
RUN pnpm install --frozen-lockfile
COPY web/ ./
COPY LICENSE NOTICE /app/
COPY contracts/*.json /app/contracts/
COPY core/identity/src/test/resources/identity/ /app/core/identity/src/test/resources/identity/
COPY reader/src/main/assets/ /app/reader/src/main/assets/
COPY branding/ /app/branding/
COPY catalogs/ /app/catalogs/
RUN pnpm run build:assets \
 && mkdir /app/web-licenses \
 && cp node_modules/react/LICENSE /app/web-licenses/react-LICENSE \
 && cp node_modules/react-dom/LICENSE /app/web-licenses/react-dom-LICENSE \
 && cp node_modules/.pnpm/scheduler@*/node_modules/scheduler/LICENSE /app/web-licenses/scheduler-LICENSE \
 && cp node_modules/fflate/LICENSE /app/web-licenses/fflate-LICENSE \
 && cp node_modules/@noble/hashes/LICENSE /app/web-licenses/noble-hashes-LICENSE

# Only the version file, bundle metrics and service worker depend on the commit.
ARG QUINIO_VERSION=dev
RUN QUINIO_VERSION="$QUINIO_VERSION" node scripts/build-offline.mjs

FROM postgres:16-bookworm AS postgres_tools

FROM python:3.12-slim AS dependencies
WORKDIR /app
COPY server/pyproject.toml server/uv.lock ./
RUN --mount=type=cache,target=/root/.cache/uv \
    pip install --no-cache-dir uv==0.13.13 \
 && UV_PROJECT_ENVIRONMENT=/opt/venv uv sync --locked --no-dev --no-install-project --compile-bytecode

FROM python:3.12-slim AS base

ENV PYTHONUNBUFFERED=1 \
    PYTHONDONTWRITEBYTECODE=1 \
    PIP_NO_CACHE_DIR=1 \
    VIRTUAL_ENV=/opt/venv \
    PATH=/opt/venv/bin:$PATH

WORKDIR /app

# Pillow's wheels carry Raqm but load FriBiDi at run time; with it the
# designed covers shape Arabic and other right-to-left scripts.
RUN apt-get update && apt-get install -y --no-install-recommends \
        postgresql-client libfribidi0 \
 && rm -rf /var/lib/apt/lists/*

# Match the supported PostgreSQL 16 server; newer dump output may not restore
# to an older major (for example transaction_timeout emitted by version 17).
COPY --from=postgres_tools \
    /usr/lib/postgresql/16/bin/psql \
    /usr/lib/postgresql/16/bin/pg_dump \
    /usr/lib/postgresql/16/bin/pg_restore \
    /usr/local/pg16/bin/
ENV PATH="/usr/local/pg16/bin:${PATH}"

COPY --from=dependencies /opt/venv /opt/venv
COPY server/pyproject.toml server/uv.lock ./
# The server is a source project. CLI scripts and the ASGI entrypoint use the same tree.
ENV PYTHONPATH=/app
COPY server/quinio_server ./quinio_server
COPY server/quire_server ./quire_server

COPY server/migrations ./migrations
COPY server/scripts ./scripts
COPY server/alembic.ini ./
# The container never writes bytecode itself, so without this every start compiles it all again.
RUN python -m compileall -q quinio_server quire_server migrations scripts

COPY --from=web_build /app/web/dist /app/web-dist
COPY --from=web_build /app/web-licenses/ /app/licenses/
COPY server/LICENSE /app/licenses/quinio-server-LICENSE
COPY LICENSE NOTICE /app/licenses/
COPY reader/src/main/assets/fonts/*.txt /app/licenses/

# Use the same build argument for API and browser reporting.
ARG QUINIO_VERSION=dev
ENV QUINIO_SERVER_VERSION=$QUINIO_VERSION

LABEL org.opencontainers.image.title="quinio-server" \
      org.opencontainers.image.source="https://github.com/vitofico/quinio" \
      org.opencontainers.image.description="Quinio Server" \
      org.opencontainers.image.licenses="AGPL-3.0-only"

EXPOSE 8000
# Entrypoint: run the migrate wrapper (per-branch, mode-aware) then start the app.
# The wrapper reads QUINIO_SERVER_PROGRESS_ENABLED / QUINIO_SERVER_AI_ENABLED.
# A stop waits at most 20 s for open requests, inside the usual 30 s before a kill,
# so the shutdown handlers get to run.
CMD ["sh", "-c", "python /app/scripts/migrate.py && exec uvicorn quinio_server.main:app --host 0.0.0.0 --port 8000 --no-access-log --timeout-graceful-shutdown 20"]
