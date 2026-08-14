#!/usr/bin/env python3
"""
Convert x-amf-examples to OAS3-compliant examples.

OAS3 rules (see https://swagger.io/docs/specification/v3_0/adding-examples/):
- Media type objects (content.<mime>) and Parameter/Header objects support a
  named `examples` map: { name: { value: ..., summary: "..." } }
- Schema objects only support an `examples` ARRAY of raw values (no names).

AMF renders every RAML example as `x-amf-examples: {name: {...}}` directly on
the schema object. If that schema is the *direct* schema of a media type,
parameter, or header, we must HOIST the examples up to a sibling `examples`
field (preserving names). Any x-amf-examples left deeper inside a schema
(e.g. on a named component schema, or nested in "properties"/"items") has no
name-preserving home in OAS3, so it becomes an examples array.
"""
import json
import sys

# Whether the target is OAS 3.0 (schema objects only support a single
# "example" value) vs OAS 3.1 (JSON Schema 2020-12 "examples" array is valid).
OAS_3_0 = False


def unwrap_example_value(example):
    """AMF sometimes wraps a single example's actual content in an extra
    {"value": <content>} layer (this happens for examples defined as a plain
    included JSON/value rather than a RAML `NamedExample` fragment map).
    Unwrap that single-key layer so we get the real example content."""
    if isinstance(example, dict) and set(example.keys()) == {"value"}:
        return example["value"]
    return example


def schema_examples_to_array(schema):
    """Recursively convert any remaining x-amf-examples in a schema subtree
    to OAS3-compliant examples (names are necessarily dropped).
    - OAS 3.1: schema `examples` array (JSON Schema 2020-12).
    - OAS 3.0: schema objects don't support `examples` at all, only a single
      `example` value, so we keep just the first example value."""
    if isinstance(schema, dict):
        if "x-amf-examples" in schema:
            examples = schema.pop("x-amf-examples")
            values = [unwrap_example_value(v) for v in examples.values()]
            if OAS_3_0:
                if values:
                    schema["example"] = values[0]
            else:
                schema["examples"] = values
        if not OAS_3_0 and "example" in schema:
            schema["examples"] = [unwrap_example_value(schema.pop("example"))]
        for key, value in schema.items():
            schema[key] = schema_examples_to_array(value)
        return schema
    elif isinstance(schema, list):
        return [schema_examples_to_array(item) for item in schema]
    else:
        return schema


def hoist_examples(container):
    """Given a media-type / parameter / header object (dict) with a `schema`
    key, hoist x-amf-examples found directly on that schema to a sibling
    named `examples` map. Then normalize whatever remains inside the schema."""
    schema = container.get("schema")
    if isinstance(schema, dict) and "x-amf-examples" in schema:
        examples = schema.pop("x-amf-examples")
        container["examples"] = {
            name: {"value": unwrap_example_value(value)}
            for name, value in examples.items()
        }
    if isinstance(schema, dict):
        container["schema"] = schema_examples_to_array(schema)
    return container


def walk(obj):
    """Recursively walk the OAS document, hoisting examples at the correct
    semantic level (content media types, parameters, headers) and falling
    back to schema-array examples everywhere else."""
    if isinstance(obj, dict):
        # Media type objects live under "content": { "<mime>": {...} }
        if "content" in obj and isinstance(obj["content"], dict):
            for media_key, media_obj in obj["content"].items():
                if isinstance(media_obj, dict):
                    obj["content"][media_key] = hoist_examples(media_obj)

        # Parameters: list of parameter objects, each may have "schema"
        if "parameters" in obj and isinstance(obj["parameters"], list):
            obj["parameters"] = [
                hoist_examples(p) if isinstance(p, dict) else p
                for p in obj["parameters"]
            ]

        # Headers: map of header-name -> header object, each may have "schema"
        if "headers" in obj and isinstance(obj["headers"], dict):
            for header_key, header_obj in obj["headers"].items():
                if isinstance(header_obj, dict):
                    obj["headers"][header_key] = hoist_examples(header_obj)

        # Recurse into everything else (this will also revisit "content",
        # "parameters", "headers" themselves, which is fine - hoisting is
        # idempotent and nested schemas still need array conversion).
        for key, value in obj.items():
            obj[key] = walk(value)

        # Catch any x-amf-examples that wasn't inside a hoisted context
        # (e.g. components.schemas.X, or nested properties/items) and turn
        # it into a schema-level example(s).
        if "x-amf-examples" in obj:
            examples = obj.pop("x-amf-examples")
            values = [unwrap_example_value(v) for v in examples.values()]
            if OAS_3_0:
                if values:
                    obj["example"] = values[0]
            else:
                obj["examples"] = values

        if not OAS_3_0 and "example" in obj:
            obj["examples"] = [unwrap_example_value(obj.pop("example"))]

        return obj
    elif isinstance(obj, list):
        return [walk(item) for item in obj]
    else:
        return obj


def normalize_servers(data):
    """Fix server variables with empty defaults to avoid invalid URL validation errors."""
    servers = data.get("servers", [])
    for server in servers:
        variables = server.get("variables", {})
        for var_name, var_def in variables.items():
            if isinstance(var_def, dict) and var_def.get("default", None) == "":
                # Replace empty default with a valid placeholder value
                if var_name == "version":
                    var_def["default"] = "v1"
                else:
                    var_def["default"] = "example.com"
    return data


if __name__ == "__main__":
    if len(sys.argv) not in (2, 3):
        print("Usage: normalize-examples.py <file.json> [oas-format]")
        sys.exit(1)

    file_path = sys.argv[1]
    oas_format = sys.argv[2] if len(sys.argv) == 3 else "OAS 3.0"
    OAS_3_0 = oas_format.strip().upper().startswith("OAS 3.0")

    try:
        with open(file_path, 'r') as f:
            data = json.load(f)

        data = normalize_servers(data)
        normalized = walk(data)

        with open(file_path, 'w') as f:
            json.dump(normalized, f, indent=2)

        sys.exit(0)
    except Exception as e:
        print(f"Error: {e}", file=sys.stderr)
        sys.exit(1)
