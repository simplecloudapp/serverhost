# Configuration Utilities

This package translates templates such as `{{ runtime.name }}` (`ConfigurationUtils`), evaluates step conditions (`Conditions`) and reads dot-separated paths (`ConfigurationPaths`).

## ConfigurationUtils

### translateString

Translates a string by replacing variables with their values from a configuration node. Variables are in the format `{{ path.to.value }}`.

```kotlin
fun translateString(input: String, configNode: ConfigurationNode): String
```

#### Parameters:
- `input`: The input string containing variables
- `configNode`: The configuration node to get values from

#### Returns:
- The translated string with variables replaced by their values

#### Example:
```kotlin
val configNode = BasicConfigurationNode.root()
configNode.node("vars").node("serverDir").set("/path/to/server")
configNode.node("vars").node("port").set(25565)

val template = "Server directory: {{ vars.serverDir }} on port {{ vars.port }}"
val translated = ConfigurationUtils.translateString(template, configNode)
// Result: "Server directory: /path/to/server on port 25565"
```

#### Default values

Use `||` to provide a value when the referenced path does not exist:

```text
{{ runtime.dynamic-ports.voicechat || 24454 }}
{{ runtime.properties.region || 'eu-central' }}
```

The default is only used for a missing path. Existing values such as `false`, `0`, or an empty string are preserved.

## Conditions

### evaluate

Evaluates a condition string that may contain variables. Variables are replaced with their values from the configuration node before evaluation.

```kotlin
fun evaluate(condition: String, configNode: ConfigurationNode): Boolean
```

#### Parameters:
- `condition`: The condition string to evaluate
- `configNode`: The configuration node to get values from

#### Returns:
- The result of the condition evaluation (true or false)

#### Supported Operators:
- `==`: Equal
- `!=`: Not equal
- `>`: Greater than
- `<`: Less than
- `>=`: Greater than or equal
- `<=`: Less than or equal
- `&&`: Logical AND
- `||`: Logical OR, outside a template. Inside one it gives the default value, as in `translateString`: `{{ runtime.properties.backup || true }} == true` is true when the property is missing.
- `exists(path)`: True if the node at `path` is present
- `!exists(path)`: True if the node at `path` is missing
- `value(path, default)`: Returns node value or `default` if node is missing

#### Example:
```kotlin
val configNode = BasicConfigurationNode.root()
configNode.node("vars").node("port").set(25565)
configNode.node("vars").node("enabled").set(true)

val condition1 = "{{ vars.port }} == 25565"
val result1 = Conditions.evaluate(condition1, configNode)
// Result: true

val condition2 = "{{ vars.enabled }}"
val result2 = Conditions.evaluate(condition2, configNode)
// Result: true
```

## Combining Configuration Nodes

You can combine multiple configuration nodes into a single node for more complex scenarios:

```kotlin
val configNode1 = BasicConfigurationNode.root()
configNode1.node("test").set(false)

val configNode2 = BasicConfigurationNode.root()
configNode2.node("test").set(true)

val combinedConfig = BasicConfigurationNode.root()
combinedConfig.node("first").set(configNode1)
combinedConfig.node("second").set(configNode2)

val template = "First test: {{ first.test }}, Second test: {{ second.test }}"
val translated = ConfigurationUtils.translateString(template, combinedConfig)
// Result: "First test: false, Second test: true"
```

## Usage in Workflows

These utilities can be used in workflow actions to:

1. Translate strings with variables from the workflow context
2. Evaluate conditions based on the workflow context
3. Make decisions based on runtime configuration

For example, in a workflow action:

```kotlin
override fun execute(stepConfig: WorkflowStepConfig, parameters: ConfigurationNode, context: WorkflowContext): ExecutionResult {
    // The context node holds `runtime`, `vars`, `time` and sections such as `secrets`.
    val contextNode = context.getContextNode()

    // Get a parameter that might contain variables, and translate it
    val templatePath = parameters.node("path").string ?: return ExecutionResult.failure("Missing parameter: path")
    val path = ConfigurationUtils.translateString(templatePath, contextNode)

    // Evaluate a condition
    val condition = parameters.node("condition").string ?: "true"
    val conditionResult = Conditions.evaluate(condition, contextNode)

    return when {
        conditionResult -> ExecutionResult.success()
        else -> ExecutionResult.failure("Condition failed for $path")
    }
}
```

## Built-in Workflow Time Variables

Workflow execution contexts also expose a built-in `time` namespace that can be used anywhere template
translation or conditions are evaluated.

Common paths:

- `{{ time.zoneId }}`: Workflow timezone, for example `Europe/Berlin`
- `{{ time.now.iso }}`: Current local timestamp in ISO-8601 format
- `{{ time.now.date }}`: Current local date, for example `2026-03-18`
- `{{ time.now.time }}`: Current local time, for example `11:15:30`
- `{{ time.now.dateTime }}`: Current local date-time without offset
- `{{ time.now.epochMillis }}`: Unix epoch milliseconds
- `{{ time.now.epochSeconds }}`: Unix epoch seconds
- `{{ time.utc.iso }}`: Current UTC timestamp in ISO-8601 format

The values are created once when the workflow context is initialized, so they stay stable for the full
workflow execution.
