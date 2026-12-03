FROM eclipse-temurin:21-jdk

WORKDIR /app

COPY src ./src
COPY web ./web
COPY seed-data ./seed-data
COPY libs ./libs
COPY *.txt ./

RUN mkdir -p out && javac -encoding UTF-8 -cp "libs/*" -d out src/*.java

EXPOSE 8090

CMD ["java", "-cp", "out:libs/*", "Main"]
