# omi-ear server — Bun on Cloud Run
FROM oven/bun:1.3.14-slim
WORKDIR /app
COPY package.json bun.lock* ./
RUN bun install --production --frozen-lockfile || bun install --production
COPY server.ts brain.ts tools.ts openai.ts agent.ts storage.ts habits.ts persona.txt ./
COPY models ./models
COPY site ./site
ENV PORT=8080
EXPOSE 8080
CMD ["bun", "server.ts"]
