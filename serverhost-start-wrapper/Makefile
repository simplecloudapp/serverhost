# Makefile for compiling the start wrapper for different platforms

# Define the output directory
OUTPUT_DIR ?= build/start-wrapper

# Define the target platforms
PLATFORMS := linux-amd64 linux-arm64 darwin-amd64 darwin-arm64

# Default target
.PHONY: all
all: check-go $(PLATFORMS) create-zip

# Check if Go is installed
.PHONY: check-go
check-go:
	@if ! command -v go >/dev/null 2>&1; then \
		echo "ERROR: Go is not installed or not in the PATH."; \
		echo "Please install Go from https://golang.org/dl/"; \
		mkdir -p $(OUTPUT_DIR); \
		echo "Go compilation was skipped because Go is not installed.\nPlease install Go from https://golang.org/dl/" > $(OUTPUT_DIR)/COMPILATION_SKIPPED.txt; \
		echo "Created $(OUTPUT_DIR)/COMPILATION_SKIPPED.txt"; \
		exit 1; \
	fi

# Create the output directory
$(OUTPUT_DIR):
	mkdir -p $(OUTPUT_DIR)

# Rule for compiling each platform
.PHONY: $(PLATFORMS)
$(PLATFORMS): $(OUTPUT_DIR)
	$(eval OS := $(word 1,$(subst -, ,$@)))
	$(eval ARCH := $(word 2,$(subst -, ,$@)))
	$(eval CURRENT_OS := $(shell uname -s | tr '[:upper:]' '[:lower:]'))
	$(eval CURRENT_ARCH := $(shell uname -m | sed 's/x86_64/amd64/' | sed 's/aarch64/arm64/'))
	$(eval IS_NATIVE := $(and $(filter $(OS),$(CURRENT_OS)),$(filter $(ARCH),$(CURRENT_ARCH))))
	@echo "Compiling for $(OS)/$(ARCH)..."
	@if [ -n "$(IS_NATIVE)" ] && [ "$(OS)" = "darwin" ]; then \
		echo "Native macOS build - using CGO for accurate memory reporting..."; \
		CGO_ENABLED=1 GOOS=$(OS) GOARCH=$(ARCH) go build -o $(OUTPUT_DIR)/start-wrapper-$@ ./cmd/wrapper; \
	else \
		CGO_ENABLED=0 GOOS=$(OS) GOARCH=$(ARCH) go build -o $(OUTPUT_DIR)/start-wrapper-$@ ./cmd/wrapper; \
	fi
	@if [ "$(OS)" = "darwin" ]; then \
		echo "Code signing for macOS..."; \
		codesign -s - -f $(OUTPUT_DIR)/start-wrapper-$@ 2>/dev/null || echo "Warning: codesign failed, binary may not run on macOS"; \
	fi
	@echo "Done with $@"

# Create a single zip file with all binaries
.PHONY: create-zip
create-zip: $(OUTPUT_DIR)
	@echo "Creating single zip file with all binaries..."
	cd $(OUTPUT_DIR) && zip start-wrapper-all.zip start-wrapper-*
	@echo "Created $(OUTPUT_DIR)/start-wrapper-all.zip"

# Clean target
.PHONY: clean
clean:
	rm -rf $(OUTPUT_DIR)

# Help target
.PHONY: help
help:
	@echo "Available targets:"
	@echo "  all        - Compile for all platforms (default)"
	@echo "  check-go   - Check if Go is installed"
	@echo "  clean      - Remove the output directory"
	@echo "  help       - Show this help message"
	@echo ""
	@echo "Available platforms:"
	@$(foreach platform,$(PLATFORMS),echo "  $(platform)";)
	@echo ""
	@echo "Usage examples:"
	@echo "  make                   - Compile for all platforms"
	@echo "  make linux-amd64       - Compile only for Linux/amd64"
	@echo "  make OUTPUT_DIR=../build/wrapper - Use a different output directory"
