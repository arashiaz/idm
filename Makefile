.PHONY: test bench cli lint clean

test:            ## run the behavioural test-suite
	python3 -m unittest discover -s tests -v

bench:           ## regenerate the benchmark report
	python3 tools/benchmark.py --reps 2 --write docs/benchmark-results.md

cli:             ## demo download from the throttled test server
	@python3 tools/throttle_server.py --size 4M --rate 512k --port 8123 & srv=$$!; \
	sleep 0.6; \
	python3 -m core http://127.0.0.1:8123/file.bin -o /tmp/demo.bin --max-conn 8; \
	status=$$?; kill $$srv 2>/dev/null; exit $$status

lint:            ## byte-compile everything (no linters required)
	python3 -m compileall -q core tools tests

clean:
	rm -rf __pycache__ core/__pycache__ tools/__pycache__ tests/__pycache__ \
	       docs/benchmark-results.json
