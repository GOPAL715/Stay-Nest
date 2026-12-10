# ===== Build Stage =====
FROM node:24-alpine AS builder
WORKDIR /app

COPY package.json package-lock.json ./
RUN npm ci

COPY . .

# Vite bakes VITE_* values in at build time; they are browser-side URLs.
ARG VITE_API_BASE_URL=http://localhost:8080
ARG VITE_ADMIN_PORTAL_URL=http://localhost:5174
ARG VITE_EMAIL_VERIFICATION_REQUIRED=true
ENV VITE_API_BASE_URL=$VITE_API_BASE_URL \
    VITE_ADMIN_PORTAL_URL=$VITE_ADMIN_PORTAL_URL \
    VITE_EMAIL_VERIFICATION_REQUIRED=$VITE_EMAIL_VERIFICATION_REQUIRED

RUN npm run build

# ===== Run Stage =====
FROM nginx:alpine
COPY nginx.conf /etc/nginx/conf.d/default.conf
COPY --from=builder /app/dist /usr/share/nginx/html

EXPOSE 80
HEALTHCHECK --interval=30s --timeout=5s --retries=3 \
  CMD wget -qO- http://localhost/ >/dev/null 2>&1 || exit 1
