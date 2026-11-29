#!/bin/sh
cd "$(dirname "$0")"
javac -encoding UTF-8 -d out src/*.java && java -Dfile.encoding=UTF-8 -cp out Main "$@"
