---
name: raml-to-oas3
description: Converts a RAML 1.0 ZIP archive (Anypoint Exchange export) to OpenAPI 3.0 or 3.1 JSON or YAML. Use this skill when asked to convert RAML to OpenAPI, OAS3, or when given a .zip file exported from Anypoint Exchange.
allowed-tools: shell
---

# RAML to OpenAPI Converter

This skill converts Anypoint Exchange RAML 1.0 ZIP archives to OpenAPI using the AMF OAS3 fork tool.

## Prerequisites

- Java 17+ installed
- Scala Build Tool (sbt) installed
- yq (for YAML output conversion)
- The `tools/amf-oas3-fork.jar` will be built automatically on first use if not present

**Automatic Check:**
The skill will verify all prerequisites are installed before attempting conversion. If any are missing, installation instructions will be displayed.

## How to use this skill

When asked to convert RAML ZIP files:

1. If the user did not specify output type, ask which output they want:
   - OpenAPI version: `OAS 3.0` or `OAS 3.1`
   - Output MIME: `application/json` or `application/yaml`

2. Identify the input ZIP file(s). They can be located:
   - In the `input/` subdirectory (e.g., `input/api.zip`)
   - In the repo root (e.g., `api.zip`)
   - At any relative path (e.g., `../somewhere/api.zip`)

3. Convert each ZIP individually using `convert-raml-to-oas.sh`:
   ```bash
   bash .github/skills/raml-to-oas3/convert-raml-to-oas.sh <path-to-zip> [output-file] "<oas-format>" "<output-mime>"
   ```

   Examples:
   ```bash
   # From input/ subdirectory
   bash .github/skills/raml-to-oas3/convert-raml-to-oas.sh input/exp-gk-omnipos-1.0.33-raml.zip output/exp-gk-omnipos-1.0.33-raml-oas3.yaml "OAS 3.0" "application/yaml"
   
   # From root directory
   bash .github/skills/raml-to-oas3/convert-raml-to-oas.sh exp-cloud4retail-1.0.5-raml.zip output/exp-cloud4retail-1.0.5-raml-oas3.json "OAS 3.1" "application/json"
   ```

4. If multiple ZIPs are present, run the single-file converter once per ZIP.

5. After conversion, show the user:
   - The output file path
   - The first 30 lines of the generated OpenAPI file
   - Any errors if conversion failed

## Notes

- The tool automatically detects the main RAML entry point inside the ZIP via `exchange.json`.
- Output is normalized to OAS 3.0/3.1: `x-tags` → `tags`, removes OAS2 fields (`consumes`, `produces`, `schemes`).
- The assembly jar is built on skill initialization if not already present.
