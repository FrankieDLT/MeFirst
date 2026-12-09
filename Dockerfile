# Compile with the JDK, then run on the smaller JRE image.
FROM eclipse-temurin:21-jdk-alpine AS build
WORKDIR /src
COPY Server.java .
RUN javac -d /out Server.java

FROM eclipse-temurin:21-jre-alpine
WORKDIR /app
COPY --from=build /out/ ./
COPY public/ ./public/
RUN adduser -D app
USER app
ENV PORT=8080
EXPOSE 8080
CMD ["java", "Server"]
