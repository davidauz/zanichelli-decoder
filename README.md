# Zanichelli-decoder

This tool decodes the file downloaded for offline use.

Inspired by [this project](https://github.com/Leone25/zanichelli-downloader)

## Manifest

I paid through the nose for this book, with real money.
I downloaded it: it's on my hard disk.
Now it’s mine, and I can do whatever I want with it.


## Requirements

The following jars are needed in the current folder:
* batik-all-1.17.jar
* pdfbox-app-3.0.4.jar
* snappy-java.jar
* sqlite-jdbc-3.55.0.0.jar
* xml-apis-ext-1.3.04.jar
* xmlgraphics-commons-2.9.jar

### Obtaining the required jars

The Makefile downloads the required jars if missing.


## Installation

Download the most recent release from [here](https://github.com/davidauz/zanichelli-decoder/releases) or click the above green button `Code` and click `Download Zip`

## How to use

To decode encrypted files:

```
java  -jar target/offline.jar
```

To turn the decoded files into PDF:

```
java -jar target/offline_to_pdf.jar
```
