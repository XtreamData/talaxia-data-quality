# What this image is built from (VERSION, Git commit and tag, build time), from the whole repository ("repo",
# given by docker-compose.yml)
FROM alpine:3.20 AS version
COPY --from=repo VERSION .git/HEAD .git/packed-ref[s] /repo/
COPY --from=repo .git/refs /repo/refs
COPY --from=repo scripts/version-info.sh /version-info.sh
RUN sh /version-info.sh /repo /version.json

# Build stage: production bundle
FROM node:22-alpine AS build
WORKDIR /src
COPY package.json package-lock.json ./
RUN npm ci --no-audit --no-fund
COPY . .
RUN npm run build

# Runtime stage: nginx serves the app and passes /api to Data Quality's server
FROM nginx:1.27-alpine
COPY nginx.conf /etc/nginx/conf.d/default.conf
COPY --from=build /src/dist /usr/share/nginx/html
COPY --from=version /version.json /usr/share/nginx/html/version.json
EXPOSE 80
