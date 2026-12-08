FROM docker.io/node:24.22.1-alpine3.23 AS base

# Install dependencies only when needed
FROM base AS deps
RUN apk add --no-cache gcompat=1.1.0-r4
WORKDIR /app

# Install dependencies
COPY package.json yarn.lock* ./
RUN yarn --frozen-lockfile --ignore-scripts;

# Rebuild the source code only when needed
FROM base AS build
WORKDIR /app

COPY --from=deps /app/node_modules ./node_modules
COPY package.json yarn.lock* eslint.config.mjs next.config.ts postcss.config.mjs tsconfig.json tsconfig.build.json jest.config.ts jest.setup.ts components.json .prettierrc .prettierignore ./
COPY p2p ./p2p
COPY public ./public
COPY src ./src

# Build and test the app
RUN yarn run test && yarn run build

# Production image, copy only the runtime files and run next
FROM docker.io/alpine:3.23.5 AS runner
WORKDIR /app

ENV NODE_ENV=production
ENV NEXT_TELEMETRY_DISABLED=1

RUN apk add --no-cache busybox=1.37.0-r31 \
    busybox-binsh=1.37.0-r31 \
    libcrypto3=3.5.10-r0 \
    libssl3=3.5.10-r0 \
    libstdc++=15.2.0-r2 \
    musl=1.2.5-r24 \
    musl-utils=1.2.5-r24 \
    ssl_client=1.37.0-r31 \
    zlib=1.4-r0 \
 && addgroup --system --gid 1001 nodejs \
 && adduser --system --uid 1001 nextjs

COPY --from=base /usr/local/bin/node /usr/local/bin/node
COPY --from=build /app/public ./public
COPY --from=build --chown=nextjs:nodejs /app/.next/standalone ./
COPY --from=build --chown=nextjs:nodejs /app/.next/static ./.next/static

USER 1001

EXPOSE 3000

ENV PORT=3000
ENV HOSTNAME="0.0.0.0"

CMD ["node", "server.js"]
