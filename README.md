# Zanichelli-decoder

This tool decodes the file downloaded for offline use.

Inspired by [this project](https://github.com/Leone25/zanichelli-downloader)

## Manifest

I paid through the nose for this book, with real money.
I downloaded it: it's on my hard disk.
Now it’s mine, and I can do whatever I want with it.


## Requirements

The following two jars are needed in the current folder:
snappy-java.jar-build_sbt2_3.jar
sqlite-jdbc-3.55.0.0.jar

### Obtaining the required jars

The Makefile is supposed to download them if missing.
In alternative, sqlite-jdbc jar can be downloaded from: [here](https://github.com/xerial/sqlite-jdbc/releases)
or:
curl -L -o sqlite-jdbc-3.55.0.0.jar "https://repo1.maven.org/maven2/org/xerial/sqlite-jdbc/3.55.0.0/sqlite-jdbc-3.55.0.0.jar"

snappy has to be compiled from source, but it is as easy as this: 

git clone https://github.com/xerial/snappy-java.git
cd snappy-java
make


## Installation

Download the most recent release from [here](https://github.com/davidauz/zanichelli-decoder/releases) or click the above green button `Code` and click `Download Zip`

## How to use

java  -jar target/offline.jar

