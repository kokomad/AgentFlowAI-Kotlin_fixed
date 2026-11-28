FROM mcr.microsoft.com/playwright:v1.65.0-noble
WORKDIR /srv
COPY package*.json ./
RUN npm ci
COPY tsconfig.json schema.sql ./
COPY src ./src
RUN npm run build && npm prune --omit=dev
EXPOSE 8080
USER pwuser
ENTRYPOINT ["npm"]
CMD ["run","start"]
