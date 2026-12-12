#!/bin/sh
cd "$(dirname "$0")"
javac -encoding UTF-8 -cp "out:libs/*" -d out src/*.java && java -Dfile.encoding=UTF-8 -cp "out:libs/*" Main "$@"
