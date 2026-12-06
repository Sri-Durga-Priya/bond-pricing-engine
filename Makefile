.PHONY: run test run-local test-local format serve bench clean

MVNW := ./mvnw
ifeq ($(OS),Windows_NT)
ifndef MSYSTEM
MVNW := mvnw.cmd
endif
endif
JAR := target/bond-engine.jar

run:
	docker build -t bond-engine .
	docker run --rm bond-engine

test:
	docker build --target builder -t bond-engine-builder .
	docker run --rm bond-engine-builder ./mvnw -B test

run-local:
	$(MVNW) -B package -DskipTests
	java -jar $(JAR)

test-local:
	$(MVNW) -B package -DskipTests
	$(MVNW) -B test

format:
	$(MVNW) -B spotless:apply

serve:
	$(MVNW) -B package -DskipTests
	java -jar $(JAR) serve --port 8080

bench:
	$(MVNW) -B package -DskipTests
	java data/generator/SyntheticBondGenerator.java 1000000 target/bench_1m.csv
	java -cp $(JAR) benchmarks/BenchmarkHarness.java target/bench_1m.csv

clean:
	$(MVNW) -B clean
