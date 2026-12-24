TARGET     := target
SQLITE_JAR := sqlite-jdbc-3.55.0.0-natives-all.jar
SNAPPY_JAR := snappy-java.jar
# CLASS PATH
CP         := .:$(SQLITE_JAR):$(SNAPPY_JAR)

ifndef JAVA_HOME
$(warning Set JAVA_HOME environment variable)
endif

JAVA  := $(JAVA_HOME)/bin/java
JAVAC := $(JAVA_HOME)/bin/javac
JAR   := $(JAVA_HOME)/bin/jar

.PHONY: all run clean

all: $(TARGET)/offline.jar

$(TARGET)/offline.jar: offline.java
	mkdir -p $(TARGET)
	$(JAVAC) --release 21 -cp $(CP) -d $(TARGET) $<
	$(JAR) cfe $@ offline -C $(TARGET) offline.class

run: $(TARGET)/offline.jar
	$(JAVA) -cp $(TARGET)/offline.jar:$(CP) offline

clean:
	rm -rf $(TARGET)
