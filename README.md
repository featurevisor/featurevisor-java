# Featurevisor Java SDK <!-- omit in toc -->

The Featurevisor Java SDK evaluates flags, variations and variables in Java and Kotlin applications, from a datafile it holds in memory.

## Table of contents <!-- omit in toc -->

- [Install](#install)
  - [Repository](#repository)
  - [Dependency](#dependency)
  - [Authentication](#authentication)
- [Create an instance](#create-an-instance)
  - [Concurrency](#concurrency)
- [Context](#context)
- [Check a flag](#check-a-flag)
- [Get a variation](#get-a-variation)
- [Get a variable](#get-a-variable)
  - [Typed methods](#typed-methods)
  - [Composed variables](#composed-variables)
- [Default values](#default-values)
- [Evaluate everything at once](#evaluate-everything-at-once)
  - [Hand results from server to client](#hand-results-from-server-to-client)
- [Sticky values](#sticky-values)
- [Update the datafile](#update-the-datafile)
  - [Merge or replace](#merge-or-replace)
  - [Refresh on an interval](#refresh-on-an-interval)
- [Child instances](#child-instances)
- [Events](#events)
  - [`datafile_set`](#datafile_set)
  - [`context_set`](#context_set)
  - [`sticky_features_set`](#sticky_features_set)
  - [`sticky_variables_set`](#sticky_variables_set)
  - [`error`](#error)
- [Diagnostics](#diagnostics)
  - [Evaluation errors](#evaluation-errors)
- [Evaluation details](#evaluation-details)
  - [Evaluation reasons](#evaluation-reasons)
- [Modules](#modules)
  - [Dependency evaluations](#dependency-evaluations)
  - [Register a module](#register-a-module)
  - [Read the datafile from a module](#read-the-datafile-from-a-module)
- [Schemas](#schemas)
  - [Create a schemas instance](#create-a-schemas-instance)
  - [Validate a value](#validate-a-value)
  - [Read the issues](#read-the-issues)
  - [Get a handle](#get-a-handle)
  - [Read constraints and choices](#read-constraints-and-choices)
  - [Read annotations](#read-annotations)
  - [Start a form](#start-a-form)
  - [Follow the values typed so far](#follow-the-values-typed-so-far)
  - [Leave out what does not apply](#leave-out-what-does-not-apply)
  - [Show what is left](#show-what-is-left)
  - [Validate again at the right time](#validate-again-at-the-right-time)
  - [Choose the messages](#choose-the-messages)
  - [Check in code](#check-in-code)
  - [Options from your application](#options-from-your-application)
  - [Read form data](#read-form-data)
  - [Validate on the server](#validate-on-the-server)
  - [Listen for changes](#listen-for-changes)
  - [Values in other shapes](#values-in-other-shapes)
  - [Patterns](#patterns)
  - [When validation fails closed](#when-validation-fails-closed)
    - [Schema diagnostics](#schema-diagnostics)
- [Close](#close)
- [OpenFeature](#openfeature)
- [CLI usage](#cli-usage)
  - [Test](#test)
  - [Benchmark](#benchmark)
  - [Assess distribution](#assess-distribution)
- [GitHub repositories](#github-repositories)
- [Development of this package](#development-of-this-package)
  - [Setting up](#setting-up)
  - [Running tests](#running-tests)
  - [Releasing](#releasing)
- [License](#license)

<!-- FEATUREVISOR_DOCS_BEGIN -->

## Install

The SDK is published to GitHub Packages. Add the repository and the dependency to your `pom.xml`:

### Repository

```xml
<repositories>
    <repository>
        <id>github</id>
        <name>GitHub Packages</name>
        <url>https://maven.pkg.github.com/featurevisor/featurevisor-java</url>
    </repository>
</repositories>
```

### Dependency

```xml
<dependencies>
    <dependency>
        <groupId>com.featurevisor</groupId>
        <artifactId>featurevisor-java</artifactId>
        <version>5.4.0</version>
    </dependency>
</dependencies>
```

Browse the [Java SDK packages](https://github.com/featurevisor/featurevisor-java/packages) for every version. The SDK supports Java 11 and later. Upgrading an existing application? Follow the [Java migration guide](https://featurevisor.com/docs/migrations/v4/java/).

### Authentication

GitHub Packages needs a token, even for public packages. Generate one with the `read:packages` scope in your [GitHub token settings](https://github.com/settings/tokens), and add it to `~/.m2/settings.xml`:

```xml
<?xml version="1.0" encoding="UTF-8"?>
<settings xmlns="http://maven.apache.org/SETTINGS/1.0.0"
          xmlns:xsi="http://www.w3.org/2001/XMLSchema-instance"
          xsi:schemaLocation="http://maven.apache.org/SETTINGS/1.0.0
                              http://maven.apache.org/xsd/settings-1.0.0.xsd">

  <servers>
    <server>
      <id>github</id>
      <username>YOUR_GITHUB_USERNAME</username>
      <password>YOUR_GITHUB_TOKEN</password>
    </server>
  </servers>

</settings>
```

See the [Java application](https://github.com/featurevisor/featurevisor-example-java) and the [Kotlin Android application](https://github.com/featurevisor/featurevisor-example-android) for complete examples.

## Create an instance

Read a [datafile](https://featurevisor.com/docs/building-datafiles/) and create an instance with it. Save this example as `Main.java`, with `featurevisor-all.json` in your working directory:

```java
import com.featurevisor.sdk.Featurevisor;
import com.featurevisor.sdk.DatafileContent;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Map;

public class Main {
    public static void main(String[] args) throws Exception {
        String json = Files.readString(Path.of("featurevisor-all.json"));
        DatafileContent datafileContent = DatafileContent.fromJson(json);
        Featurevisor f = Featurevisor.createFeaturevisor(
            new Featurevisor.FeaturevisorOptions().datafile(datafileContent)
        );
        try {
            System.out.println(f.isEnabled("checkout", Map.of("userId", "user-4")));
        } finally {
            f.close();
        }
    }
}
```

This example closes the instance at once. In a long running application, keep it for every evaluation and close it at shutdown. To fetch a datafile over HTTP instead, check for a successful status before passing the body to `DatafileContent.fromJson`. Every option is optional, so an instance can start without a datafile and [receive one later](#update-the-datafile):

| Option                              | Sets                             |
| ----------------------------------- | -------------------------------- |
| `datafile`, `datafileString`        | The datafile to evaluate         |
| `context`                           | The [instance context](#context) |
| `stickyFeatures`, `stickyVariables` | [Sticky values](#sticky-values)  |
| `logLevel`, `onDiagnostic`          | [Diagnostics](#diagnostics)      |
| `modules`                           | [Modules](#modules)              |

Create one instance and reuse it. On a server that handles many users, give each request a [child instance](#child-instances).

### Concurrency

Evaluations are safe from many threads once an instance is set up, and so are changes made meanwhile, such as `setDatafile`, `setContext`, `setStickyFeatures`, `setStickyVariables`, `addModule` and `removeModule`, on the instance or a child, from any thread. An evaluation already under way may read a change for the dependencies it reads afterwards. A package evaluation's scope is the exception: its conditions answer in one dependency session, so use it only on the thread that runs its callback. Call `close` once nothing evaluates with the instance any more. Module, event and diagnostic callbacks synchronize any state of their own.

## Context

Context is a plain map of [attribute](https://featurevisor.com/docs/attributes/) values. The instance keeps a context of its own, and each evaluation can add to it.

Set it when creating the instance:

```java
Featurevisor f = Featurevisor.createFeaturevisor(new Featurevisor.FeaturevisorOptions()
    .datafile(datafileContent)
    .context(Map.of("country", "nl")));
```

Add to it later with `setContext`, or replace it by passing `true` as the second argument:

```java
f.setContext(Map.of("userId", "user-4"));

f.setContext(Map.of(
    "userId", "user-2",
    "country", "nl"
), true);
```

Context passed to an evaluation is merged over the instance context for that call only:

```java
Map<String, Object> context = Map.of(
    "userId", "user-4",
    "country", "nl"
);

f.isEnabled("checkout", context);
```

`getContext()` returns the instance context, and `getContext(Map.of("country", "de"))` shows it merged with extra values without storing them.

Dates compare as portable timestamp strings, `Instant`, `java.util.Date`, `OffsetDateTime` or `ZonedDateTime`, by their instant, truncated to milliseconds. Offsets stay within 14 hours and years within 1 and 9999. `LocalDate` and `LocalDateTime` name no instant, so they are not accepted.

## Check a flag

`isEnabled` reads a [flag](https://featurevisor.com/docs/flags/). Dutch users have the new `checkout`:

```java
Map<String, Object> context = Map.of(
    "userId", "user-4",
    "country", "nl"
);

if (f.isEnabled("checkout", context)) {
    // show the new checkout
}
```

## Get a variation

`getVariation` returns the [variation](https://featurevisor.com/docs/variations/) of a feature, or `null` if the feature is disabled or has none:

```java
String variation = f.getVariation("pricing", context);

if ("treatment".equals(variation)) {
    // show the new pricing
}
```

For `user-4` it returns `"control"`, and for `user-2` it returns `"treatment"`.

## Get a variable

`getVariable` reads a [feature variable](https://featurevisor.com/docs/variables/#feature-variables) with a feature key and a variable key. For `user-4`, the `netherlands` rule sets the buy button's label to `"Nu kopen"`:

```java
Object label = f.getVariable("buyButton", "label", context);
```

With a context as its second argument, it reads a [global variable](https://featurevisor.com/docs/variables/#global-variables) instead. `supportEmail` returns `"support-nl@example.com"` for `user-4`:

```java
Object email = f.getVariable("supportEmail", context);
```

Two keys mean a feature variable, and one key a global variable. The typed methods below follow the same rule.

Treat returned maps and lists as read only. The SDK can share them with its datafile rather than copy them on every evaluation, so copy a value before changing it, and never change a datafile after passing it to the instance.

### Typed methods

Each typed method returns `null` when the value has a different type, and never converts it. `getVariableInteger` returns `null` for the string `"1"`, and `getVariableBoolean` returns `null` for `"true"`.

| Method                 | Returns                       |
| ---------------------- | ----------------------------- |
| `getVariableBoolean`   | `Boolean`                     |
| `getVariableString`    | `String`                      |
| `getVariableInteger`   | `Integer`                     |
| `getVariableDouble`    | `Double`, whole or fractional |
| `getVariableArray`     | `List`                        |
| `getVariableObject<T>` | `T`, or `Map<String, Object>` |
| `getVariableJSON<T>`   | `T`, decoded JSON             |
| `getVariableJSONNode`  | A Jackson `JsonNode`          |

```java
Map<String, Object> settings = f.getVariableObject("checkoutSettings", context, null);
// {currency=EUR, paymentMethods=[card]}
```

For a feature variable, pass a `Class` or a Jackson `TypeReference` to decode it into your own type, and get `null` when it does not decode:

```java
ButtonStyle style = f.getVariableObject(
    "buyButton",
    "style",
    context,
    ButtonStyle.class
);

List<PaymentMethod> methods = f.getVariableArray(
    "checkout",
    "paymentMethods",
    context,
    new TypeReference<List<PaymentMethod>>() {}
);
```

`getVariableJSONNode` suits a value of unknown shape. A `json` variable whose text does not parse returns `null` from `getVariable`, `getVariableJSON` and `getVariableJSONNode`.

### Composed variables

Read a [composed global variable](https://featurevisor.com/docs/variables/#compose-values) like any other global variable. For a string `compose` alias, choose the getter for the source's type, such as `getVariableString` for an alias of `supportEmail`. It returns what the source's own getter returns, including decoded JSON and `null`, with no wrapper or copy.

A composition is evaluated in this order:

1. A sticky value for the whole variable, which skips everything after it.
2. Root `conditions`. When they miss, no source is read and no override runs. The result is `disabledValue` when supplied, otherwise `null`, with reason `conditions_unmet`.
3. The sources, with their own sticky values, the context and modules taking part as usual.
4. The [overrides](https://featurevisor.com/docs/variables/#override-composed-values), which run as they do for any global variable.

Compositions have no `defaultValue` or `useDefaultWhenDisabled`. With no override match, the reason is `variable_composed`, and a match reports `variable_override_rule`, with `getVariableOverridePaths()` listing every override that changed the value. Only the outer map of a composition is fresh, so treat what it holds as read only.

Cycles, and chains of more than 256 dependencies, fail the whole evaluation. A thread stack too small for a chain fails it the same way, so getters never throw `StackOverflowError`.

## Default values

Pass `defaultVariationValue` or `defaultVariableValue` in `OverrideOptions` for when an evaluation produces no value, such as a feature missing from the datafile:

```java
Object label = f.getVariable(
    "buyButton",
    "label",
    context,
    new Featurevisor.OverrideOptions().defaultVariableValue("Buy")
);
```

A default counts as given whenever it is set, so `""`, `0`, `false` and `null` are all valid defaults.

A failed variation or variable returns the call's default whatever failed: a module's `beforeEvaluation` or `afterEvaluation`, the evaluation or its dependencies, a global variable's included. The detailed evaluation carries it too, with reason `error`. Without a default, a failed read returns `null`.

## Evaluate everything at once

`getFeatureEvaluations` evaluates every loaded feature, or only the keys you pass:

```java
EvaluatedFeatures evaluations = f.getFeatureEvaluations(
    context,
    List.of("checkout", "pricing", "buyButton"),
    null
);
// checkout:  enabled
// pricing:   enabled, variation control
// buyButton: enabled, variation treatment, variables {label: Nu kopen}
```

`getVariableEvaluations` does the same for global variables:

```java
Map<String, Object> variables = f.getVariableEvaluations(
    context,
    List.of("supportEmail", "checkoutSettings"),
    null
);
```

Pass `null` as the keys to evaluate them all. To see what is loaded without evaluating anything:

- `getFeatureKeys()` lists every feature in the datafile, enabled or not.
- `getVariableKeys()` lists global variables, and `getVariableKeys("buyButton")` lists that feature's variables.
- `hasVariations("pricing")` is `true` when a feature has variations, and `false` for an unknown feature.

### Hand results from server to client

Both results have the shape [sticky values](#sticky-values) take. A server can evaluate once per request and pass the results to its client, so the first render matches what the server saw. The JavaScript SDK's [sticky values](https://featurevisor.com/docs/sdks/javascript/#hand-results-from-server-to-client) read them in a browser.

## Sticky values

Sticky values take precedence over the datafile. Use them to keep a user's result fixed, to answer before a datafile has loaded, or in unit tests:

```java
Featurevisor f = Featurevisor.createFeaturevisor(new Featurevisor.FeaturevisorOptions()
    .stickyFeatures(Map.of(
        "checkout", Map.of("enabled", true),
        "pricing", Map.of("enabled", true, "variation", "treatment")
    ))
    .stickyVariables(Map.of(
        "supportEmail", "support@example.com"
    )));
```

A sticky feature can also set `variables`. Change sticky values later with `setStickyFeatures` and `setStickyVariables`. Both merge by default, and replace the whole map when the second argument is `true`:

```java
f.setStickyFeatures(Map.of(
    "checkout", Map.of("enabled", false)
), true);
```

Treat sticky maps as read only once given to an instance, and change them only through these methods.

## Update the datafile

`setDatafile` gives the instance a newer datafile, parsed or as a JSON string:

```java
boolean accepted = f.setDatafile(datafileContent);
```

It returns `true` when the datafile is accepted, even if nothing changed, and `false` when it is rejected or the instance is closed. A rejected datafile leaves the previous one in place and is reported through [diagnostics](#diagnostics).

### Merge or replace

By default, the new datafile is merged into the current one:

- Its features, segments and global variables replace those with the same keys.
- Definitions it does not contain are kept.
- Its `revision` and `schemaVersion` are taken.

Pass `true` to replace the current datafile entirely. Do this when refreshing a complete datafile, so definitions removed from it do not linger:

```java
f.setDatafile(datafileContent, true);
```

Merging is what lets one instance hold datafiles for several [targets](https://featurevisor.com/docs/targets/), loaded as each part of the application needs them. See [Loading datafiles on demand](https://featurevisor.com/docs/use-cases/on-demand-datafiles/).

### Refresh on an interval

Fetch the datafile again every few minutes:

```java
HttpClient client = HttpClient.newHttpClient();
HttpRequest request = HttpRequest.newBuilder(URI.create(datafileUrl))
    .timeout(Duration.ofSeconds(30))
    .build();

ScheduledExecutorService scheduler = Executors.newSingleThreadScheduledExecutor();
scheduler.scheduleAtFixedRate(() -> {
    try {
        HttpResponse<String> response = client.send(request, HttpResponse.BodyHandlers.ofString());
        if (response.statusCode() == 200) {
            f.setDatafile(response.body(), true);
        }
    } catch (InterruptedException e) {
        Thread.currentThread().interrupt();
    } catch (Exception e) {
        System.err.println("Could not refresh datafile: " + e.getMessage());
    }
}, 5, 5, TimeUnit.MINUTES);
```

A failed fetch keeps the previous datafile. `setDatafile` does not throw for an invalid datafile, it reports it through diagnostics. Call `scheduler.shutdownNow()` when you stop, since `close()` does not stop your scheduler. Each accepted update emits [`datafile_set`](#datafile-set).

## Child instances

A server handles many users at once, so give each request a child with its own context:

```java
ChildInstance child = f.spawn(Map.of(
    "userId", "user-4",
    "country", "nl"
));

child.isEnabled("checkout");
```

- The child copies the parent's context keys when it is spawned, and its own values win. Keys the parent adds later still reach it.
- Sticky values are not inherited. Pass `Featurevisor.SpawnOptions` as the second argument when the child needs some.
- A child has the parent's evaluation methods, plus `getContext`, `setContext`, `setStickyFeatures`, `setStickyVariables`, `on` and `close`.
- `close()` removes the child's listeners, including the ones it registered on its parent.

## Events

`on` subscribes to an event and returns a `FeaturevisorUnsubscribe`, whose `unsubscribe()` stops it.

### `datafile_set`

Emitted for every accepted datafile:

```java
FeaturevisorUnsubscribe subscription = f.on(FeaturevisorEventName.DATAFILE_SET, event -> {
    String revision = (String) event.get("revision");
    String previousRevision = (String) event.get("previousRevision");
    Boolean revisionChanged = (Boolean) event.get("revisionChanged");
    Boolean replaced = (Boolean) event.get("replaced");
    List<?> features = (List<?>) event.get("features");
    List<?> variables = (List<?>) event.get("variables");
    List<?> segments = (List<?>) event.get("segments");

    // evaluate the listed features and variables again
});

subscription.unsubscribe();
```

`replaced` says whether the datafile replaced the previous one or merged into it. `features` and `variables` list the keys whose results may have changed: those added, updated or removed, and those that depend on them through conditions, segments and composition sources, however indirectly. Evaluate those again and you have everything that changed.

`segments` lists the segments whose definitions were added, changed or, on a replace, removed. If a new datafile has the `netherlands` segment take Belgium too, `segments` is `["netherlands"]`, and `features` and `variables` include `checkout` and `supportEmail`, whose conditions read it. The first datafile lists every feature, global variable and segment. `sections` lists the changed entries of each [datafile section](#read-the-datafile-from-a-module), such as `schemas`.

### `context_set`

Emitted by `setContext`:

```java
f.on(FeaturevisorEventName.CONTEXT_SET, event -> {
    Map<?, ?> context = (Map<?, ?>) event.get("context"); // the new instance context
    List<?> keys = (List<?>) event.get("keys"); // the top level keys whose values changed
});
```

`keys` compares values, so a key set again to the value it already holds is not listed. Starting from the instance context `{"userId": "user-4", "country": "nl"}`:

```java
f.setContext(Map.of(
    "country", "de"
));
// keys: ["country"]

f.setContext(Map.of(
    "country", "de",
    "plan", "paid"
));
// keys: ["plan"]

f.setContext(Map.of(
    "userId", "user-4",
    "country", "de"
), true);
// keys: ["plan"]
```

A replace also lists the keys it removed, as `plan` above. Maps and lists compare item by item, and numbers by value, so `30` and `30.0` are the same, but a map or list given again as the same object counts as changed, since it may have been changed in place.

### `sticky_features_set`

Emitted by `setStickyFeatures`, with `features`, every feature that had a sticky value before the call or has one after it, and `replaced`:

```java
f.on(FeaturevisorEventName.STICKY_FEATURES_SET, event -> {
    List<?> features = (List<?>) event.get("features");
});
```

### `sticky_variables_set`

Emitted by `setStickyVariables`, with `variables` and `replaced`:

```java
f.on(FeaturevisorEventName.STICKY_VARIABLES_SET, event -> {
    List<?> variables = (List<?>) event.get("variables");
});
```

### `error`

Emitted for every diagnostic at `ERROR`:

```java
f.on(FeaturevisorEventName.ERROR, event -> {
    FeaturevisorDiagnostic diagnostic = (FeaturevisorDiagnostic) event.get("diagnostic");
});
```

## Diagnostics

The SDK reports what happens during evaluation as diagnostics, at one of five levels: `FATAL`, `ERROR`, `WARN`, `INFO` and `DEBUG`. By default, those at `INFO` and above go to the console with a `[Featurevisor]` prefix.

`DEBUG` shows how each value was evaluated, which helps when a result surprises you. Set the level when creating the instance, or later:

```java
Featurevisor f = Featurevisor.createFeaturevisor(new Featurevisor.FeaturevisorOptions()
    .logLevel(FeaturevisorLogLevel.DEBUG));

f.setLogLevel(FeaturevisorLogLevel.WARN);
```

The Java SDK does not report `condition_read_missing`, the optional `DEBUG` diagnostic for a comparison that [reads its other side](https://featurevisor.com/docs/conditions/#compare-with-another-value) and finds nothing on one side.

To send diagnostics somewhere other than the console, pass a handler:

```java
Featurevisor f = Featurevisor.createFeaturevisor(new Featurevisor.FeaturevisorOptions()
    .onDiagnostic(diagnostic -> {
        // send diagnostic.getLevel(), getCode(), getMessage() and getDetails() to your observability system
    }));
```

Every diagnostic has a level, a code, a message and a details map. Values about an evaluation, such as `featureKey`, `variableKey`, `reason` and `evaluation`, are in the details. The module, module name and original error say where an error came from, when known. A handler that throws stops neither other handlers nor evaluations.

### Evaluation errors

`conditions_parse_error` is an `ERROR` diagnostic for malformed stringified conditions. It fires once per selector per datafile load, on first read for v4 datafiles and during `setDatafile` for v3 datafiles. Its details contain `conditions` with the raw string, `entityType` and `entityKey`.

The whole malformed selector evaluates to `false`, even under `not`, while other entities keep working and `setDatafile` returns `true` for an otherwise valid datafile. A malformed root gate is unmet and reports `conditions_unmet`.

`condition_unsupported` is a `WARN` diagnostic for conditions written for a newer release than the SDK, such as an operator or a `valueFrom` source it does not know. Its details contain `entityType`, `entityKey`, `construct`, naming what the SDK did not know, and the datafile's `featurevisorVersion`. It fires once per definition and datafile, and a package's conditions, such as a schema's, report it too. The whole conditions block that holds the construct evaluates to `false`, even under `not`, as a parse failure does. Upgrade the SDK, or keep the construct out of the datafile with [`engines`](https://featurevisor.com/docs/targets/#applications-on-older-sdks) on its target.

Replacing an entity, either in a full replacement or a partial merge, allows its diagnostic to fire again. Retained entities do not repeat it.

Dependency cycles fail the whole evaluation with reason `error`. SDK evaluation errors return the ordinary false or `null` result, and other entities keep working.

## Evaluation details

The `evaluate` methods return how a value was reached, not only the value:

```java
f.evaluateFlag("checkout", context);
f.evaluateVariation("pricing", context);
f.evaluateVariable("buyButton", "label", context);
f.evaluateVariable("supportEmail", context);
```

For `user-4`, `evaluateFlag` returns an `Evaluation` with these getters answering:

| Getter             | Value               |
| ------------------ | ------------------- |
| `getType()`        | `"flag"`            |
| `getKey()`         | `"checkout"`        |
| `getFeatureKey()`  | `"checkout"`        |
| `getReason()`      | `"rule"`            |
| `getBucketKey()`   | `"user-4.checkout"` |
| `getBucketValue()` | `89312`             |
| `getRuleKey()`     | `"netherlands"`     |
| `getEnabled()`     | `true`              |

Every evaluation has a type, a key and a reason. `getKey()` names the datafile entry it read: the feature's key, or the one a module's `beforeEvaluation` redirected to, a global variable's own key, or a package entry's key. The others are `null` unless they apply:

- `getFeatureKey()`, `null` for global variables and package evaluations
- `getBucketKey()` and `getBucketValue()`, from 0 to 100,000, and the `getRuleKey()` that matched
- `getEnabled()`, `getVariation()` and `getVariationValue()`
- `getVariableKey()`, `getVariableValue()`, `getVariableSchema()` and `getVariable()`, the global variable's definition
- `getVariableOverrideKey()` and `getVariableOverrideIndex()` when a keyed override matched, and `getVariableOverridePath()` for a nested one
- `getVariableOverridePaths()`, every override path matched in order, for [accumulating overrides](https://featurevisor.com/docs/mutations/#accumulate-overrides). The singular getters describe the last match
- `getConditions()` when a [root gate](https://featurevisor.com/docs/conditions/) stopped the evaluation
- `getError()` when evaluation failed
- `getDetails()`, a package's answer, such as a [schema](#schemas) validation's

### Evaluation reasons

[Test specs](https://featurevisor.com/docs/testing/) can assert them.

| Reason                        | Meaning                                                                          |
| ----------------------------- | -------------------------------------------------------------------------------- |
| `feature_not_found`           | The feature is not in the datafile                                               |
| `disabled`                    | The feature is disabled                                                          |
| `no_variations`               | A variation was requested from a feature without variations                      |
| `variation_disabled`          | A disabled feature returned its `disabledVariationValue`                         |
| `variable_not_found`          | The feature variable or global variable is not in the datafile                   |
| `variable_default`            | The variable returned its default value                                          |
| `variable_composed`           | A global variable read its composition sources with no override match            |
| `variable_disabled`           | A disabled feature returned the variable's disabled value                        |
| `variable_override_variation` | A feature variable override matched inside a variation                           |
| `variable_override_rule`      | A feature variable override or global variable override matched                  |
| `conditions_unmet`            | Root conditions did not match. See `getConditions()`                             |
| `no_match`                    | No rule, allocation or variation matched, or the bucket fell outside the rollout |
| `forced`                      | A `force` entry supplied the result                                              |
| `sticky`                      | A sticky value supplied the result                                               |
| `rule`                        | A matching rule supplied the result                                              |
| `allocated`                   | Bucketing allocated the result                                                   |
| `error`                       | Evaluation failed. See `getError()`                                              |

A package's evaluation has its own type and reasons, such as a schema validation's type `schema` and reasons `valid`, `invalid` and `schema_not_found`, and `error` as every type has it.

## Modules

A module hooks into evaluation. It can change the context before an evaluation, change the result after it, or decide how users are bucketed. Every part is optional:

```java
FeaturevisorModule auditModule = new FeaturevisorModule("audit")
    .setup(api -> {
        api.onDiagnostic(diagnostic -> {
            // diagnostics at this module's own level
        });

        api.reportDiagnostic(new FeaturevisorDiagnostic()
            .level(FeaturevisorLogLevel.INFO)
            .code("module_ready")
            .message("Ready for revision " + api.getRevision()));
    })
    .beforeEvaluation(options -> {
        // type, feature key, variable key and context
        Map<String, Object> context = new HashMap<>(options.getContext());
        context.put("plan", "paid");
        return options.copy().context(context);
    })
    .afterEvaluation((evaluation, options) -> {
        // check evaluation.getType(), and return evaluation.copy() with a change
        return evaluation;
    })
    .observeEvaluation((evaluation, options) -> {
        // options.getSource() is application, dependency or bulk
        // log evaluation.getError() when the reason is error
    })
    .bucketKey(options -> options.getBucketKey())
    // between 0 and 100,000
    .bucketValue(options -> options.getBucketValue())
    .close(() -> {
        // clean up when the instance closes
    });
```

`beforeEvaluation` and `afterEvaluation` run for flags, variations and both kinds of variable, every module in registration order, and must return the options and the evaluation, changed or not. To change them, return new ones: options from `options.copy()` with a new context map, never writing into the options or the context given, which other evaluations of the same call share, and an evaluation from `evaluation.copy()`, never changing the one given, since a package's details may be shared and read only. A `beforeEvaluation` or an `afterEvaluation` that returns `null` fails the evaluation, naming the module, as one that throws does. A variable evaluation without a feature key is a global one. `afterEvaluation` runs only for an evaluation that completes, so one that failed skips it, one that failed while evaluating included, such as when a `bucketKey` hook throws, which still gets the call's default variation or variable value, as every failed evaluation does.

They run for a package's evaluations too, such as a [schema](#schemas) validation, with `getType()` `schema` and the schema's key in `getKey()` instead of a feature key, so context `beforeEvaluation` adds reaches the schema's conditions too. A module that changes every evaluation in `afterEvaluation` changes the validation's answer too, so check the type before changing one.

`observeEvaluation` sees every evaluation the caller gets, errors included, once each, after `afterEvaluation`. What it returns is ignored, and the evaluation is the caller's own, so read it and never change it. An exception it throws is reported once per module and datafile revision as `module_observer_error`, while the modules after it still observe. `options.getSource()` is `application` for a getter, a child's or a package's method, `dependency` for an evaluation another one asked for, observed before the one that asked, and `bulk` for the reads `getFeatureEvaluations` and `getVariableEvaluations` make. A read a module or an observer makes meanwhile, or another thread does, is `application`. `options.getContext()` is the context after every `beforeEvaluation`. A dependency that failed is not observed, since its failure reaches the evaluation that asked for it. An observer can be set after its module is added.

The before evaluation, after evaluation and observe phases each use the module membership at the start of that phase, and the bucket key and bucket value phases each use their own. Adding or removing a module during a phase does not change the iteration already in progress.

If `setup` throws, the module is not registered. The SDK removes the diagnostic subscriptions it made, reports `module_setup_error`, and calls its `close` if it has one.

### Dependency evaluations

[Conditions](https://featurevisor.com/docs/conditions/) and [composition members](https://featurevisor.com/docs/variables/#compose-values) are evaluated through modules too. Their options answer `getDependencyOf()`, naming the requesting evaluation by type, feature key and variable key. `getDependencyPurpose()` is `condition` for an eligibility check and `composition` for a consumed member value. Direct calls have neither.

When tracking consumed evaluations, skip eligibility checks, not every read with a requester, since a variation read through a composition can be an experiment exposure. Within one call, an evaluation that reads the same dependency again with the same inputs and purpose reads it once, so callbacks can run fewer times than there are reads. Two evaluations that read the same dependency each have it evaluated and observed, since a module may answer each of them differently. The inputs are compared by value when the context holds text, booleans, Java's own immutable numbers, dates, `java.time` values, UUIDs, characters, enum constants, and lists, maps and arrays of them, at most 4,096 values nested at most 64 deep. A context holding anything else, or more, has its dependencies read each time. Return the same result for the same input during one evaluation, and pass values that change through the context.

### Register a module

Pass modules when creating the instance, or add them later:

```java
Featurevisor f = Featurevisor.createFeaturevisor(new Featurevisor.FeaturevisorOptions()
    .modules(List.of(auditModule)));

Runnable remove = f.addModule(trackingModule);

// later
remove.run();
f.removeModule("audit");
```

### Read the datafile from a module

A package, such as [schemas](#schemas), reads the datafile through the API `setup` receives:

- `getGeneration()` counts what evaluations read: the number grows with every new datafile, context, sticky value and module, before any listener hears of the change. A package that keeps what it worked out keeps this number beside it, and works it out again once the number is another.
- `getEntry(section, key)` returns an entry of a section, a top level key besides Featurevisor's own whose value is an object, such as `schemas`. Treat it as read only. `getEntryKeys(section)` lists a section's keys.
- `matchConditions(conditions, context, options)` answers the package's own conditions with the instance's engine, segments and feature leaves included. `MatchConditionsOptions` readers answer leaves only the package knows, such as `input`. [`valueFrom`](https://featurevisor.com/docs/conditions/#compare-with-another-value) reads either side from them, `{ "input": "email" }`, or from the context and variables as any comparison does, so an attribute compares with a field, and a field with a global variable. A condition that cannot be answered does not match and reports `condition_match_error` or `evaluation_error`, and one the SDK does not know reports `condition_unsupported`.
- `evaluate(new PackageEvaluationRequest(type, key).context(context), scope -> ...)` answers for the package's own entry as a getter evaluates a flag. Every module's `beforeEvaluation` runs first, with `getType()` and `getKey()` naming the entry, and the conditions the callback answers with `scope.matchConditions(conditions, readers)` read the context the modules leave, in one dependency session. The callback answers `new PackageAnswer(reason, details)`, and the `Evaluation` built from it, with the request's type and key, goes through `afterEvaluation` and is observed. Build the package's result from the evaluation that comes back. An exception in `beforeEvaluation`, in the callback or in `afterEvaluation`, or a condition that cannot be answered, answers `error` with one `evaluation_error`, and `afterEvaluation` never sees it. Once a condition has failed, every later `matchConditions` throws the same failure, so a callback that catches cannot answer in part. To fail, throw: a callback that answers `error`, or no reason, fails as if it had thrown.
- `read(request, scope -> ...)` reads the entry the same way without answering for it, such as for a field's description, and returns the callback's result as it is. No `afterEvaluation` runs, nothing is observed, and a condition that cannot be answered fails only itself. It was named `evaluate` before.

Feature and variable leaves reach modules as dependencies, naming the package's entry as their requester. A module with no evaluation callbacks, such as a package's, costs evaluations nothing.

## Schemas

`featurevisor-schemas` validates data against the [schemas](https://featurevisor.com/docs/schemas/#validate-application-data) your datafiles deliver, with the instance you already have, and the same rules, messages and conditions as `@featurevisor/schemas` in JavaScript.

The package is experimental, so a minor release can change its API. [What stays the same](https://featurevisor.com/docs/schemas/#what-stays-the-same) lists what only a major release changes.

The examples validate `signUp` as [Test the rules](https://featurevisor.com/docs/schemas/mutations/#test-the-rules) shows it whole. It words a few issues itself and gives no field a title. Where an example reads annotations or choices, it adds those of [Schema annotations](https://featurevisor.com/docs/schemas/annotations/), and says so.

Where Java has a convenience JavaScript lacks, this README says so: `getField()` on an issue, `toAttributes()` on constraints, `getFlattened()` on a result, `getTitle()` on a choice and `info.read(path)` in a check are this SDK's own, not part of the shared API.

### Create a schemas instance

The schemas package is a separate artifact, released with the same version as the SDK:

```xml
<dependency>
  <groupId>com.featurevisor</groupId>
  <artifactId>featurevisor-schemas</artifactId>
  <version>5.4.0</version>
</dependency>
```

Create it from the SDK instance, not a child, since a child has a context of its own. Call it `s`, as the SDK instance is `f`:

```java
import com.featurevisor.schemas.Schemas;

Schemas s = Schemas.create(f);
```

It holds no copy of the schemas. Every call reads the datafile `f` has now, so a [new datafile](#update-the-datafile) applies at the next validation. Validate once `f` has its datafile, as you would evaluate flags. Compiled schemas are kept until a datafile changes them, and handles are safe to share between threads.

### Validate a value

```java
Map<String, Object> value = Map.of(
    "email", "user-1@example.com",
    "confirmEmail", "user-1@example.com",
    "displayName", "A",
    "country", "nl",
    "accountType", "personal"
);

SchemaResult result = s.validate("signUp", value);

if (!result.isValid()) {
    // show result.getIssues() beside the form's fields
} else {
    // send or store result.getValue()
}
```

- `s.validate(key, value)` returns a `SchemaResult`: the value that was checked, or its issues. It never coerces, fills defaults or strips keys the schema allows. Jackson writes it as `{"value": ...}` when it passes and `{"issues": [...]}` when it does not, as the JavaScript package's result is.
- `getValue()` is [what was checked](https://featurevisor.com/docs/schemas/#send-what-was-checked), the value as the rules [read it](https://featurevisor.com/docs/schemas/#read-what-people-enter): without what is empty or left out, and with text trimmed. With nothing to leave out or trim, it is the object you gave, a request class included, and what you gave never changes. Otherwise it is made of maps and lists.
- `s.isValid(key, value)` returns a boolean, where you need no value back.
- `s.parse(key, value)` returns that same value, or throws a `SchemaException`, for a server or a script that wants a value or a stop. Give it a class or a `TypeReference` to get your own type: `s.parse("signUp", body, SignUp.class)` validates, then converts what was checked with Jackson, whether the rules changed the value or not. A value that cannot become the type throws an `IllegalArgumentException`.
- All three take a context as a third argument, merged over the instance's, for the [conditions](https://featurevisor.com/docs/schemas/mutations/#read-the-context) a schema's rules read.
- `validateAsync`, `isValidAsync` and `parseAsync` answer with a `CompletableFuture`, for [checks in code](#check-in-code) that wait. `parseAsync` fails the future with the `SchemaException`. The synchronous calls wait for those checks.
- A validation runs as the schema's own evaluation, so a [module](#modules)'s `beforeEvaluation` sees it, with type `schema` and the schema's key, and context the module adds reaches every condition, as it does for flags. `afterEvaluation` and `observeEvaluation` see it too, with reason `valid`, `invalid` or `schema_not_found`, and `getDetails()` a map with `valid`, the schema's `hash` and each issue's `path`, `code` and `mutation`, never a value or a message. The result follows what comes back: `valid` passes the value, and `error`, or `invalid` with no issues, fails it closed with one `refineError`. A mutation whose condition cannot be answered, such as one reading a dependency cycle, fails the value closed too. Checks in code run after the evaluation.
- `s.getKeys()` lists the schemas the datafile has, in name order by code point, and `s.has(key)` says whether it has one.

A key the datafile does not have [fails closed](#when-validation-fails-closed): every value fails, with one `schemaNotFound` issue, and a `schema_not_found` [diagnostic](#diagnostics) at `WARN`, once per key. A target that forgot to deliver a schema is noticed rather than letting everything through.

A value can be maps, lists, strings, numbers, booleans and `null`, a Jackson `JsonNode`, or any object Jackson can convert, such as a request class with getters. A key with a `null` value is there, and a key that is missing is not.

A `SchemaException` has the schema's key, its issues and `getFlattened()`, the issues by field, so one handler answers every bad request:

```java
@PostMapping("/sign-up")
public ResponseEntity<?> signUp(@RequestBody Map<String, Object> body) {
    try {
        Object value = s.parse("signUp", body);
        return ResponseEntity.ok(accounts.create(value));
    } catch (SchemaException error) {
        return ResponseEntity.badRequest().body(error.getFlattened());
    }
}
```

### Read the issues

Every issue has a message, a path of object keys and list indices, the code of the rule that failed, its params and the schema validated. `issue.getField()` gives its path as a form names a field, such as `items.0.name`:

```java
SchemaIssue issue = result.getIssues().get(0);

issue.getMessage(); // Use at least 2 characters
issue.getField();   // displayName
issue.getCode();    // minLength
issue.getParams();  // {minLength=2, length=1}
issue.getSchema();  // signUp
```

Jackson writes it as JavaScript's issue is:

```json
{
  "message": "Use at least 2 characters",
  "path": ["displayName"],
  "code": "minLength",
  "params": { "minLength": 2, "length": 1 },
  "schema": "signUp"
}
```

An issue about a value of an object that allows any key carries the value's key as `params.key`, never over a `key` the issue has of its own, so a message can say `{key} is too long`.

Validation reports every issue it finds, so a form can mark every field at once. This message is the schema's own, from its [messages](https://featurevisor.com/docs/schemas/#word-the-issues). An issue the schema does not word has a default message in English. It names the path and what it found, such as `Value at "displayName" must be at most 40 characters long (got 41).`, or the field's [title](https://featurevisor.com/docs/schemas/annotations/#title-the-fields) where it has one, `Display name must be at most 40 characters long.`, with the title in `title` in the params too. An issue whose rule a [mutation](https://featurevisor.com/docs/schemas/mutations/) set names it in `getMutation()`, which Jackson leaves out when no mutation did.

| Code                                   | Raised when                                                                          | Params                                                                                                           |
| -------------------------------------- | ------------------------------------------------------------------------------------ | ---------------------------------------------------------------------------------------------------------------- |
| `type`                                 | The value has another type                                                           | `type`, `received`                                                                                               |
| `const`, `enum`                        | The value is not one allowed                                                         | `const`, or `options` and `titles`, or `optionSource`                                                            |
| `minimum`, `maximum`                   | A number is out of range                                                             | The limit and `value`                                                                                            |
| `exclusiveMinimum`, `exclusiveMaximum` | A number is at or past a limit it must stay within                                   | The limit and `value`                                                                                            |
| `multipleOf`                           | An integer is not a whole multiple                                                   | `multipleOf` and `value`                                                                                         |
| `minLength`, `maxLength`               | A string is too short or too long                                                    | The limit and `length`                                                                                           |
| `pattern`, `format`                    | A string has the wrong shape                                                         | `pattern` or `format`                                                                                            |
| `minItems`, `maxItems`                 | A list has too few or too many items                                                 | The limit and `count`                                                                                            |
| `uniqueItems`                          | A list repeats an item                                                               | `index` of the first repeat                                                                                      |
| `required`, `additionalProperties`     | A key is missing, or there is one it does not allow                                  | `key`, and `dependentOn`, the key that [brings it](https://featurevisor.com/docs/schemas/#require-keys-together) |
| `oneOf`                                | No branch matches, or more than one does                                             | `matches`                                                                                                        |
| `refine`                               | An `issues` entry matches, or a [check in code](#check-in-code) fails                | `refine`, the entry's key, and the entry's own `params`                                                          |
| `refineError`                          | A check in code throws, a limit has no value, or the schema itself cannot be applied | `refine`, for a check in code                                                                                    |
| `schemaNotFound`                       | The datafile has no such schema or field                                             | `schema`, and `field`                                                                                            |

`IssueCode` holds the codes as constants, such as `IssueCode.REQUIRED`, so a branch on one cannot be mistyped. They are plain strings, so a code of your own, such as `taken`, works as well.

A `required` issue's path is the missing key's, and an `additionalProperties` issue's is the extra key's, so a form shows both beside the field they are about.

A `format` is one of three: `date`, such as `2026-01-31`, `date-time` and `semver`. Any other shape of text, such as an email address, is a `pattern` your project writes.

`result.getFlattened()` groups the messages by field, in the shape of Zod's `flattenError`, for showing them without a form library, and so does `getFlattened()` on a `SchemaException`:

```java
result.getFlattened();
// {"formErrors":[],"fieldErrors":{"displayName":["Use at least 2 characters"]}}
```

Validation promises no order. `Schemas.orderIssues` sorts issues as people read the form, by a handle's fields in their [order](#read-annotations), for a summary at the top or for focusing the first field with one:

```java
SchemaHandle signUp = s.get("signUp");

List<SchemaIssue> ordered = Schemas.orderIssues(result.getIssues(), signUp);

String first = ordered.get(0).getField(); // displayName
```

Both take any issue with a path, so one your server answers with, under a code of its own, goes beside its field like the rest. `SchemaIssue.of(path, code, message)` builds one, and `Schemas.flattenIssues` groups any list of issues by field:

```java
SchemaIssue taken = SchemaIssue.of(List.of("email"), "taken", "That email is registered");

List<SchemaIssue> all = new ArrayList<>(result.getIssues());
all.add(taken);

FlattenedIssues body = Schemas.flattenIssues(Schemas.orderIssues(all, signUp));
// {"formErrors":[],"fieldErrors":{"displayName":["Use at least 2 characters"],"email":["That email is registered"]}}
```

`FlattenedIssues`, `FieldConstraints`, `SchemaOption` and `SchemaProgress` serialize to JSON as JavaScript's types are, so a front end reads `formErrors` and `fieldErrors`, and constraints with `required`, `minLength` and the rest, leaving out what is unset.

### Get a handle

A handle is one schema as an object your code holds: it validates, and describes the schema's fields, constraints, choices and annotations for a form. `s.get(key)` gives one:

```java
SchemaHandle signUp = s.get("signUp");

signUp.validate(value);
// the same result as s.validate("signUp", value)
```

A handle is stable and reads the current datafile whenever it is used, so keep one for the life of the application. A handle made per call is correct, and costs only the field handles it would have kept. `s.get(key, options)` gives the same handle for the same `HandleOptions` object, so build the options once. A key the datafile lacks keeps no handle.

| Member                                               | What it is                                                                                          |
| ---------------------------------------------------- | --------------------------------------------------------------------------------------------------- |
| `validate`, `isValid`, `parse`                       | As on `s`, without the key                                                                          |
| `validateAsync`, `isValidAsync`, `parseAsync`        | The same as a `CompletableFuture`, for [checks in code](#check-in-code)                             |
| `field(path)`                                        | The handle of one field, such as `field("displayName")`                                             |
| `getFields()`                                        | An object's fields' handles, in [order](#read-annotations), each with its `getName()`               |
| `getConstraints()`, `getFieldConstraints()`          | HTML validation attributes, by field path on an object, [below](#read-constraints-and-choices)      |
| `getOptions()`, `getFieldOptions()`, `option(value)` | Its choices, by field path on an object, and one choice by value                                    |
| `getRenderAs()`                                      | What its rules say the field renders as, such as `RenderAs.SELECT`                                  |
| `getAnnotations()`                                   | Its [annotations](#read-annotations)                                                                |
| `startingValues(saved)`                              | The values [a form starts with](#start-a-form)                                                      |
| `fromFormData(data)`                                 | A value read from [form data](#read-form-data)                                                      |
| `withInput(input)`                                   | The same handle with an [input](#follow-the-values-typed-so-far), such as the values typed so far   |
| `isExcluded()`                                       | Whether the field [does not apply](#leave-out-what-does-not-apply) now                              |
| `getPayload()`                                       | With an input, that input [as the rules read it](#leave-out-what-does-not-apply)                    |
| `getProgress()`                                      | The fields required now, and those [without a value](#show-what-is-left)                            |
| `getReads()`                                         | The fields its rules and checks in code read                                                        |
| `getDependents(path)`                                | The fields to [validate again](#validate-again-at-the-right-time) when one changes                  |
| `getVersion()`                                       | Text that changes when the same value could [validate otherwise](#validate-again-at-the-right-time) |
| `subscribe(listener)`                                | A call when `getVersion()` [changes](#listen-for-changes)                                           |
| `getHash()`                                          | Text the build writes, which changes with the schema or what its conditions read                    |
| `getKey()`, `getPath()`, `getName()`                 | The schema's key, and the field's path and own name                                                 |

`field` takes a field name as form libraries write it: `address.city`, `items.0.name` or `items[0].name`, and `items[].name` for every item alike. A list's row is `field(index)` too, so `signUp.field("invites").field(1)` is the same field as `field("invites.1")`, and an index that is not a whole number from 0 to 999999999 throws an `IllegalArgumentException`. A key a path would read otherwise, one with a dot or a bracket in it, an empty key, `*`, or digits that read as a row's index, is quoted in brackets as JSON quotes text, `labels["member.joined"]` or `labels["2024"]`, as form data names it too. Every path a handle writes quotes such a key the same way: its `getPath()`, an issue's `getField()` and `params.field`, the keys of flattened issues, `getReads`, `getDependents`, `getProgress` and an object's constraints and options, so each reads back through `field` as the same field. A form's messages take the quoted path. It follows references, and goes into a nullable object and the [branches one field tells apart](https://featurevisor.com/docs/schemas/#tell-objects-apart). It stops at any other `oneOf`. A field's handle reports issues with paths relative to the field, and a path the schema lacks fails closed with `schemaNotFound`.

Form libraries validate an empty field by passing no value, and Java has none apart from `null`. So a field's handle reads `null` as the rules read it, as missing, as [Count an empty input as missing](https://featurevisor.com/docs/schemas/#count-an-empty-input-as-missing) says, unless the field says `blank: value`. `signUp.field("taxId").validate(null)` passes, `signUp.field("displayName").validate(null)` reports `required`, since `signUp` requires a display name, and `signUp.field("password").validate(null)` reports `type`, since its `blank: value` keeps null as a value, which is not text. `SchemaHandle.ABSENT` says there is no value at all, as JavaScript's `undefined` does, and a field fails with it only if it is required, as a key that is missing does.

Before the datafile has arrived, or when its target does not deliver the schema, `getHash()` is `null`, so a form can wait for it.

### Read constraints and choices

`getConstraints()` are named after HTML attributes, so a template spreads them onto an input:

```java
signUp.getFieldConstraints();
// email: required
// confirmEmail: required
// displayName: required, minLength 2, maxLength 40
// password: minLength 8
// country: required
// accountType: required
// taxId: none
// referredBy: minLength 2
// invites: multiple

FieldConstraints constraints = signUp.field("displayName").getConstraints();
constraints.isRequired();   // true
constraints.getMinLength(); // 2
constraints.getMaxLength(); // 40

constraints.toAttributes();
// {required=true, minlength=2, maxlength=40}, for a template
```

- `isRequired()`, when the key is required, so an input left empty fails
- `getMinLength()` and `getMaxLength()`, from the same rules on a string
- `getMin()` and `getMax()`, from a number's limits, so an `integer` with `exclusiveMinimum: 0` has a minimum of 1
- `getStep()`, for an `integer`: its `multipleOf`, or 1. A `number` has none, and a number input without one refuses `1.2`, so write `step="any"` before the attributes
- `isMultiple()`, for a list, such as a multiple select, with its `getMinItems()` and `getMaxItems()`, so an add button can stop at the limit and a counter say "3 of 20"

An input left empty fails only some fields. A nullable field reads it as `null`, an unchecked box as `false` and a list with nothing chosen as an empty list, so those leave `required` out. `pattern` is left out too, since browsers compile patterns their own way, and validation still checks it.

`getOptions()` lists a field's choices in the order of its rules, each with what its [annotations](https://featurevisor.com/docs/schemas/annotations/#label-the-choices) say, and `option(value)` finds one, for showing a value saved earlier. With the titles that Label the choices gives `country`:

```java
SchemaHandle country = signUp.field("country");

country.getOptions();
// [{value=nl, title=Netherlands}, {value=de, title=Germany}]

country.option("nl").getTitle(); // Netherlands
country.option("fr");            // null
```

A field without choices has none, so `getFieldOptions().get("country")` can be missing and `getOptions()` is empty. A schema the datafile lacks has no constraints and no choices, so a form renders before its datafile arrives.

`getRenderAs()` answers the switch every generic form writes, from the field's rules alone:

| `RenderAs`          | From                                              |
| ------------------- | ------------------------------------------------- |
| `TEXT`              | `type: string`, or a nullable one                 |
| `DATE`, `DATE_TIME` | A string with that `format`                       |
| `VERSION`           | A string with `format: semver`                    |
| `NUMBER`            | `type: integer` or `type: number`                 |
| `BOOLEAN`           | `type: boolean`, or `const: true`                 |
| `SELECT`            | Any other `enum`, `const` or `oneOf` of constants |
| `MULTISELECT`       | A list whose items are choices                    |
| `OBJECT`, `LIST`    | An object, or any other list                      |

Any other `oneOf` has no `RenderAs`, and `getRenderAs()` answers `null`. Your own annotation, such as `input: select`, still wins over it. `RenderAs.getValue()` is the name JavaScript uses, such as `date-time`.

### Read annotations

A handle's `getAnnotations()` are its node's own, and `getFields()` gives an object's fields in its `order`. With the annotations of [Schema annotations](https://featurevisor.com/docs/schemas/annotations/):

```java
signUp.getAnnotations().get("title");                        // Create your account
signUp.field("email").getAnnotations().get("placeholder");   // user-1@example.com
signUp.field("country").getAnnotations().get("default");     // nl

signUp.getFields().stream().map(SchemaHandle::getPath).collect(Collectors.toList());
// [displayName, email, country, accountType, address, ...]
```

The three fields `order` lists come first, and the rest follow in name order by code point, as in every SDK.

An object whose annotations say `readOnly: true`, its own, beside a reference or from a mutation, makes every field inside it read only too: their `getAnnotations()` say `readOnly: true`, whatever their own say.

Each field from `getFields()` is the handle `field` gives, with its own `getName()` and its `getPath()`, the name form libraries and issues all use. An object field's fields follow its own [`order`](https://featurevisor.com/docs/schemas/annotations/#order-nested-fields), a referenced schema's included, and a handle from `withInput` follows the mutations that [change it](https://featurevisor.com/docs/schemas/annotations/#change-the-order-by-condition). A field or schema the datafile lacks has no annotations. [Schema annotations](https://featurevisor.com/docs/schemas/annotations/) writes them.

### Start a form

`startingValues` gives the values a form starts with, each field's [`default`](https://featurevisor.com/docs/schemas/annotations/#start-a-field-with-a-value), and `startingValues(saved)` puts a saved record's own values over them:

```java
signUp.startingValues();
// {country=nl}

Map<String, Object> saved = new HashMap<>();
saved.put("id", 7);
saved.put("displayName", "Ada");
saved.put("accountType", null);

signUp.startingValues(saved);
// {displayName=Ada, country=nl}
```

- A key the schema does not have is left out, such as the record's `id`, since it would fail the whole form.
- An object the object around it does not require starts only from a saved record, never from the defaults inside it, so a form never starts an optional group, such as a co-applicant, that nobody asked for. A saved optional group that holds no value at all, such as `{}` or only blank text where its fields say `blank: absent`, as a form keeps a group nobody opened, is one nothing was saved for, so a restored draft validates as it did. A group that holds only the value of an excluded field keeps it.
- A field saved as `null` starts empty, never from its default, so nobody's cleared answer comes back. A record that is `null` itself is no record, and starts from the defaults. Java cannot tell a record with no value from one saved as `null`, so `startingValues(null)` starts with no record.
- A default follows the [mutations](https://featurevisor.com/docs/schemas/mutations/) that match, in the context and for the values the form starts with. Pass a context second for another context.
- `signUp.field("invites[]").startingValues()` is what a new row of a list starts with.

It checks nothing and changes nothing you give it. Before the datafile has arrived it gives an empty map.

### Follow the values typed so far

A handle's constraints and choices describe the schema's own rules, with the mutations whose conditions read only the context applied, such as a rollout's or a country's. `withInput(input)` gives the same handle with an input, such as a form's values, and the [mutations](https://featurevisor.com/docs/schemas/mutations/) that match it applied. A tax ID then shows as required once a business account is chosen, before anything is sent:

```java
Map<String, Object> values = Map.of(
    "accountType", "business",
    "country", "nl"
);

signUp.field("taxId").getConstraints().isRequired();                  // false
signUp.withInput(values).field("taxId").getConstraints().isRequired(); // true
```

Every member follows the input, at every depth: `getConstraints()`, `getOptions()`, `getRenderAs()`, `getAnnotations()`, `getFields()` and `field`. Make one where you render rather than keeping one, and make another when a value changes, since a view answers for the input as it was when it was made. A handle follows the instance's context, with an input or without, so after `f.setContext(Map.of("plan", "paid"))` both `signUp.getFieldConstraints()` and a view's give the display name a maximum of 80, from the `longerNames` mutation. A mutation that reads the input applies only in a view. `withInput(input, context)` takes a context of its own, under which a view made from a view keeps its own. `getReads()` lists the fields that the conditions of a handle's mutations and issues read, so a form can render again only when one of them changes. For `signUp`, that is `[accountType, country, confirmEmail, email, displayName, invites[].admin]`.

A field's handle from a view validates a value in its place in the input. Its own rules run, and so do the schema's [issues](https://featurevisor.com/docs/schemas/#issues) about the field, judged on the whole input, so one step of a form shows that the email addresses differ:

```java
SchemaHandle view = signUp.withInput(Map.of(
    "email", "user-1@example.com",
    "confirmEmail", "user-2@example.com"
));

view.field("confirmEmail").validate("user-2@example.com").getIssues().get(0).getMessage();
// The email addresses do not match
```

An issue still waits while a field it compares is missing or of the wrong type, as when validating the whole value. `signUp.field("confirmEmail")`, with no input, has nothing to compare with, so it runs only the field's own rules.

`withInput` on a field of a view keeps the view's whole input and puts the value given in the field's place, so a component handed `view.field("address")` can make its own view of the address, and the rules around it, such as an address that applies once billing differs from shipping, still see the rest. On a field's handle with no view, nothing says what is around the field, so it is judged as if it applied.

### Leave out what does not apply

A field the schema [excludes](https://featurevisor.com/docs/schemas/#leave-out-what-does-not-apply) stays in `getFields()`, so your form chooses whether to hide it or keep its place. `isExcluded()` says which, and `getPayload()` is the input as the rules read it. `signUp` leaves the tax ID out of a personal account:

```java
SchemaHandle view = signUp.withInput(Map.of(
    "email", "user-1@example.com",
    "displayName", "Ada",
    "accountType", "personal",
    "taxId", "NL123456789B01"
));

view.getFields().stream().filter(field -> !field.isExcluded());
// every field but taxId

view.getPayload();
// {email=user-1@example.com, displayName=Ada, accountType=personal}
```

`getPayload()` also leaves out what is empty and trims what the schema trims, and the fields of a variant the input has not chosen. It validates nothing, so it suits a draft, or a form library that submits its own copy of the values. It is `null` outside a view.

To send or store a value, use what `validate` or `parse` returns, which leaves out the same and passed every rule, as [Send what was checked](https://featurevisor.com/docs/schemas/#send-what-was-checked) explains. Nothing checks an excluded field, and a request can hold anything in one, so never store the body itself.

### Show what is left

`getProgress()` lists every field required now, and those of them without a value, for "2 of 6 filled" or a list of what is missing. It counts the fields that take a value, never an object, so a required object's own fields count whether it holds a value yet or not. A list with nothing in it is missing, and so is a value that is no longer one of the field's choices, such as overnight delivery after the country changed. It follows the values, inside the objects and rows they hold, and validates nothing:

```java
SchemaProgress progress = signUp.withInput(Map.of(
    "accountType", "business",
    "displayName", "Ada"
)).getProgress();

progress.getRequired();
// [email, confirmEmail, displayName, country, accountType, taxId]

progress.getMissing();
// [email, confirmEmail, country, taxId]
```

### Validate again at the right time

One field's change can make another wrong. `getDependents` gives the fields to validate again when a field changes, whether or not the rules that read it match now, so a form checks those and no others:

```java
signUp.getDependents("accountType");     // [taxId]
signUp.getDependents("email");           // [confirmEmail, displayName]
signUp.getDependents("invites.2.admin"); // [invites.2.name]
```

What a [check in code](#check-in-code) or an [option source](#options-from-your-application) says it reads is in `getReads()` too, and the field it checks is one of their dependents. So a city looked up by country is looked up again when the country changes.

`getDependents` keeps one promise: validate the field that changed and those it names, and every issue is right again. Some of the names can surprise:

| When this changes                    | This is a dependent                           | Why                                                 |
| ------------------------------------ | --------------------------------------------- | --------------------------------------------------- |
| `lines.0.qty`                        | The field of a check that reads `lines`       | What is inside a list or a group is part of it      |
| `other.city`                         | A field required while `other` exists         | Filling in the city makes the group exist           |
| `address.city`, in an optional group | `address.zip`, which the group requires       | A group nobody filled in requires nothing           |
| `tags.0`                             | `tags`, when its items may not repeat         | The list holds that issue, not the item             |
| `country`, which sets postcode rules | The field of a check that reads the postcode  | A check waits while a field it reads is malformed   |
| `invites.0.email`                    | `invites[].email`, checked for a unique email | A check's field keeps its `[]`, for every other row |
| Any field                            | `""`, when a check has no path                | It judges the whole value                           |

It names what reads the field itself first, then what reads the groups around it, the nearest first, then what reads the fields inside it, and last the fields of checks in code. It leaves out the fields at or inside the one that changed, since validating it covers them.

The rules can change while a form is open too. `getVersion()` changes when the same value could validate otherwise: with a datafile that changes the schema, and with what its rules read from the context or the sticky values, such as a limit your application fetched late. A change nothing reads, such as a locale, keeps it, and it holds no attribute's value, only a digest of what was read. Validate again when it does:

```java
SchemaHandle order = s.get("order");
String before = order.getVersion();

f.setContext(Map.of("depositLimit", 500));

order.getVersion().equals(before); // false
```

### Choose the messages

`SchemasOptions` words every schema's issues, per code, as a template or a `Message`, a function of the params:

```java
Schemas s = Schemas.create(f, new SchemasOptions()
    .message("required", "This field is required")
    .message("maxLength", (params, info) ->
        params.get("length") + " of " + params.get("maxLength") + " characters"));
```

A `HandleOptions` on `s.get` words one form, in the shape a schema's [messages](https://featurevisor.com/docs/schemas/#word-the-issues) take. Build it once, outside the code that handles each request, since the same options object gives the same handle:

```java
HandleOptions leaderboard = new HandleOptions().messages(Map.of(
    "displayName", Map.of(
        "maxLength", "Names on the leaderboard fit {maxLength} characters")));

SchemaHandle leaderboardSignUp = s.get("signUp", leaderboard);
```

A key that holds a map is a field's path, as [`field`](#get-a-handle) reads one, so `Map.of("address.city", Map.of("required", "Which city?"))` words the same field as `Map.of("address", Map.of("city", Map.of("required", "Which city?")))`, and an item is `[]` at any index. A key that holds a message, text or a `Message`, is an issue code. `message(field, code, template)` words one code at one field, as `messages` words many.

An object that takes any key words a key it requires by that key, and its values by `*`, alike when the whole value is validated and when a field's handle validates one, in a schema's messages and a form's. An item of a list without a title of its own takes the list's, in its default message and in the `title` param, so `{title}` is never empty for one.

For each issue, the first of these that words it wins:

1. A check in code's own message, then the form's.
2. The schema's own, and then the `message` of its [issues](https://featurevisor.com/docs/schemas/#issues) entry.
3. The application's, from `SchemasOptions`.
4. The default, in English.

A `Message` that returns `null` passes to the next message in the list. A `translate` on `SchemasOptions` gets each issue, with the message chosen and the context, and returns what the issue says, or `null` to keep it.

With translations, a project writes every message as text or every one as a key, such as `errors.required`, and `translate` turns each into text:

```java
Schemas s = Schemas.create(f, new SchemasOptions()
    .message("required", "errors.required")
    .message("pattern", "errors.pattern")
    .translate((issue, info) -> translate(issue.getMessage(), issue.getParams(), info.getContext())));
```

`translate` is your translation function. A key reaches `translate` as written, since the package fills a message's `{placeholders}` and changes nothing else, and the last step hands a key on unchanged. Titles and choices' titles can be keys too, which your components translate as they render them, as [Rendering forms](https://featurevisor.com/docs/use-cases/rendering-forms/#use-translation-keys) shows. An issue's `title` and `titles` params hold them as written, so translate those keys before a message names them.

### Check in code

Some checks need your application, such as whether a display name is taken. Give them to a handle with `HandleOptions.refine`, each a `Refinement` with a key and a check, and the path it checks, a message and `reads` as it needs them:

```java
HandleOptions checks = new HandleOptions()
    .refine(Refinement.of("nameAvailable", "displayName",
            (displayName, info) -> names.isAvailable((String) displayName))
        .message("That display name is taken"));

SchemaHandle signUp = s.get("signUp", checks);

SchemaResult result = signUp.validate(value);
```

- A check gets the value at its path, and a `CheckInfo` with the context and the input, where `info.read("country")` reads another field, a convenience of this SDK. Both are as the rules [read them](https://featurevisor.com/docs/schemas/#read-what-people-enter), so a check never sees an empty or excluded field. The input is the whole value, except in a field's handle outside a [view](#follow-the-values-typed-so-far) taken at the schema's root, where it is the field's value. It returns `true` when the value passes, or `false` when it fails. `Refinement.withParams` takes a check that answers a `CheckResult`, `CheckResult.fail(Map.of("name", name))`, a failure whose params its message fills, such as `{name} is taken`, now or as a stage with `Refinement.asyncWithParams`.
- It runs after the schema's rules, and only for a field the value's rules have now, under the mutations that match, so none runs for a field of a variant the context does not offer. It runs only when nothing at or inside its path has an issue already, so a name that is too short never reaches your database. Checks on one field run in the order given, lookups first, and stop at the first that fails, waiting for one that answers later, so a typo a checksum finds is never sent to the API the next check asks.
- Without a path, the check gets the whole value, and runs only when the value has no issue at all. `reads` names other fields whose issues hold it back too, such as `items` for a check of an order's total.
- A field's handle runs a check with `reads` only when every field it reads is inside that field, since the handle holds nothing else. A check of `emergencyContacts` that reads `emergencyContacts[].primary` runs on `signUp.field("emergencyContacts")`. On the handle of one row, `[]` names the other rows, so it does not. A check that reads another field runs on the schema's handle, and on a field's handle from `withInput`, which holds the whole input.
- Its issue has code `refine` and the `refine` param `"nameAvailable"`, with the params it gave and the field's title, which its own params never replace. A check that throws gives `refineError`, and validation fails closed, with a [`schema_check_error`](#schema-diagnostics) diagnostic that carries the error. So does a check whose params are not JSON values, such as a `Date` or an object of your own class, since issues carry JSON values only, and the error names the param.
- `Refinement.async` takes a check returning a `CompletionStage`. `validate` waits for it, and `validateAsync` returns a `CompletableFuture` instead. Cancelling that future stops waiting for the checks. It does not reach the work your application started. An error before a check runs, such as one your `translate` throws, fails the future, as a check's own failure does.

A check runs once for every row or value its path reaches, and an asynchronous validation makes those calls at the same time, so a list of 1,000 rows makes 1,000 calls at once. A check that calls your API can keep its answers by value, or limit how many calls it makes at a time.

### Options from your application

Some lists only your application can answer for, such as cities for a `city` field, as [Rendering forms](https://featurevisor.com/docs/use-cases/rendering-forms/#suggest-choices-from-your-api) adds. Give a handle an `OptionSource` with `HandleOptions.optionSource`, with a key, a path, and a `search`, a `lookup` or both:

```java
HandleOptions sources = new HandleOptions()
    .optionSource(OptionSource.of("cities", "city")
        .reads("country")
        .search((query, info) -> cities.search((String) info.read("country"), query))
        .lookup((city, info) -> cities.find((String) info.read("country"), (String) city))
        .message("Choose a city from the list"));

SchemaHandle signUp = s.get("signUp", sources);
SchemaHandle city = signUp.withInput(Map.of("country", "nl")).field("city");

List<SchemaOption> suggestions = city.search("am").join();
// [{value=Amsterdam}, {value=Amersfoort}]

city.lookup("Utrecht").join();
// {value=Utrecht, title=Utrecht}
```

- `search(query, info)` returns choices shaped like `getOptions()`, or values alone. A handle's `search` passes it the values given to `withInput`, as the rules read them, so the cities follow the country. `canSearch()` says whether a field has a source that searches.
- `lookup(value, info)` returns the choice for a value, `true` when it carries nothing more, or `null` when there is none. A handle's `lookup(value)` returns the schema's own choice first, then the source's, for showing a value saved earlier.
- Validation runs `lookup` as a [check in code](#check-in-code), after the schema's rules, only for a value that is there, and not while a field `reads` names has an issue. A field's handle from `withInput` runs it with the whole input, so a field checked as the user types is looked up too. A value it cannot find has code `enum` and the `optionSource` param, worded by its message, and otherwise `Value at "city" is not one of its choices.` A lookup that throws gives `refineError` and `schema_check_error`, as a check does.
- `searchAsync` and `lookupAsync` take sources that answer later. Sources that only search change nothing for validation, and suit a field that takes any text but suggests some.

A field whose schema lists its own choices validates against them first, so a lookup only sees a value they allow. On a server, give the same key a `lookup` against your database, so its issue matches the browser's.

### Read form data

A form posted to a server arrives as names and texts, such as a servlet's `getParameterMap()`. Validation never coerces, so read them by the schema's types first. `fromFormData` takes any of three shapes: a map of each name to its texts, a raw `application/x-www-form-urlencoded` body as a string, or an ordered list of name and text pairs. Any other input is an `IllegalArgumentException` that says what it expected.

```java
Map<String, List<String>> data = Map.of(
    "email", List.of("user-1@example.com"),
    "displayName", List.of(" Ada "),
    "country", List.of("nl"),
    "accountType", List.of("personal"),
    "submit", List.of("Sign up")
);

Object read = signUp.fromFormData(data);
SchemaResult result = signUp.validate(read);
```

- A map's values can be lists or arrays, so a servlet's `getParameterMap()`, a `Map<String, String[]>`, goes in as it is. A `Map` groups the texts of one name together, so a name posted twice keeps its texts in the order they came, whatever came between.
- `signUp.fromFormData(body)` reads a raw body in the order it was posted, decoded as a browser decodes it: a plus is a space, a bad escape stays as written, bytes that are not UTF-8 read as U+FFFD, and an empty pair names no field.
- `signUp.fromFormData(pairs)` takes a list of `Map.Entry` values, or of two item arrays or lists, in the order given.

| Form data                                      | Value                                                   |
| ---------------------------------------------- | ------------------------------------------------------- |
| Names such as `address.city` or `items.0.name` | Nested maps and lists                                   |
| A quoted key, as `labels["member.joined"]`     | That key, a dot or digits in it too                     |
| A name given several times, or `tags[]`        | A list, for a list field                                |
| An empty string                                | Missing, or `null` for a nullable field that is no list |
| A sign and digits in an `integer` field        | A number, and any other text stays text                 |
| A decimal in a `number` field                  | A number, with a point and an exponent                  |
| A number too large to hold, such as an ID      | The text, which the field's type refuses                |
| `on` or `true` in a `boolean` field            | `true`                                                  |
| `false`, or a box left unchecked               | `false`, as a checkbox sends nothing                    |
| A name the schema does not describe            | Left out, such as a submit button's                     |
| A `__proto__`, `prototype` or `constructor`    | Left out, so no form reaches a prototype                |
| A required list with nothing chosen            | `[]`, as a multiple select sends nothing                |
| Rows by index, `items.0` and `items.4`         | In index order, numbered from 0                         |
| A row whose inputs were all empty              | `{}`, so every row posted stays                         |
| An empty item named by its index, `tags.1`     | `""`, so the items after it keep their place            |

Unchecked boxes and empty required lists read this way at every depth, even inside an object no input names. Only a box reads a missing answer as `false`: a question whose choices are `true` and `false` stays missing until someone answers it. An optional object no input names stays absent, whatever it requires, as a form that never touched it leaves it, so an optional address that needs a city stays absent rather than failing.

Each name is read as validating walks to its field, under the [mutations](https://featurevisor.com/docs/schemas/mutations/) the value read so far brings. A row and the value of an object that allows any key read under the mutations their own value brings, a field several variants share is read by the variant the value chooses, so an account number `0042` stays text for a bank and becomes 42 for a card, and a key an open object allows is read as text. The form is read again under what it read until a reading comes back that it has read before, starting from the handle's own place with no input. Text a field cannot take, such as `yes` for a boolean, stays text, and validation reports its `type`. So does `55.000` in an integer field, which a Dutch reader writes for fifty five thousand, rather than becoming 55.

A list's rows come in index order and are numbered from 0, so a form that removed a row reads the rest in order, and every row it posts stays, whatever its index.

Mutations can bring fields, such as a payment method a business account adds. `fromFormData` reads by the schema as the instance's context and what it read so far make it, reading again until two readings agree, so those fields are read too. Give it a request's context as a second argument:

```java
signUp.fromFormData(body, Map.of("country", "nl"));
```

### Validate on the server

`parse` answers a request with the value that was checked or a `SchemaException`, as the handler under [Validate a value](#validate-a-value) shows. The handler gets [what was checked](https://featurevisor.com/docs/schemas/#send-what-was-checked), without any field the schema leaves out, whatever the request sent.

A rule changed in your project reaches the browser and the server at their next datafile, so the two never disagree. A schema whose conditions read who is asking, such as `longerNames` reading `plan`, needs the request's context. Pass it as the third argument of `parse`:

```java
Object value = s.parse("signUp", body, Map.of("plan", user.getPlan()));
```

JavaScript also has `formAction`, which answers a form posted to a server action, and generated types per schema. Neither has a counterpart in this SDK.

### Listen for changes

Code without hooks renders again from `subscribe`, which calls back when the handle's [`getVersion()`](#validate-again-at-the-right-time) changes, and returns a `FeaturevisorUnsubscribe` that stops it. A new datafile that changes the schema counts, and so does a change to a schema it references, or to a segment, flag or global variable its conditions read, such as `paying` or `strictNames`, since a schema's [`hash`](#get-a-handle) covers them, even in a datafile that keeps its revision. So does a change to the context or the sticky values its rules read, set by `f.setContext`, while one nothing reads, such as a locale, calls nothing:

```java
SchemaHandle country = s.get("signUp").field("country");

FeaturevisorUnsubscribe stop = country.subscribe(() -> render(country.getOptions()));
```

A change that touches none of these calls nothing. `s.close()` stops every listener the instance started and removes its module from the Featurevisor instance.

### Values in other shapes

A decimal type, such as `BigDecimal` or `BigInteger`, is read as a double, as JavaScript reads every number. One too large for a double is not finite, and fails `type`, and two integers a double cannot tell apart are the same. A class with getters, a record or an enum goes through Jackson's `convertValue`. A map with keys that are not text reads them as their text, and two keys that read alike, such as `1` and `"1"`, fail the value closed with a `refineError` issue rather than one taking the other's place. So does a value nested too deeply to read, so a hostile request body is a bad request and never an exception.

What a request can make a validation do is bounded by its size:

- a branch of a `oneOf` judges a value once, whichever branches lead to it, so a schema whose branches lead back to it takes as long as the value is big
- a check in code finds the issues at its place without reading every other row's
- a schema keeps the rules of 256 combinations of its mutations, since a value chooses the combination
- 4,096 field handles are kept for a handle, then it starts again, and only paths of 256 characters or fewer are kept, in the parsed paths and in a handle's field handles
- 1,024 missing keys are reported, then the report starts again
- 256 steps in a form name or a field's path. A longer name is left out, and a field with a longer path is validated on its own and has no dependents
- 1,024 rows past the end of a list, so a field further out is validated on its own
- 128 references deep, which is how deep a tree of nodes that each reference the tree's schema can go. A thread with 512 KB of stack or more reads that deep, and a validation that runs out of stack fails closed with a `refineError` issue. `startingValues`, `getPayload` and `getProgress` need the same room

### Patterns

Schema patterns are JavaScript regular expressions with the `u` flag, and they mean the same here: `$` is the end of the value, `\s` is JavaScript's whitespace, and `.` reads an emoji as one character, as lengths do. A pattern that does not compile with `u`, such as `[a-z\_]`, fails every value. So do `\p{L}` and named groups, which Java reads otherwise. Lint keeps them out of the schemas a target delivers, so no translation is attempted. A match that reads more than 5,000,000 characters gives up and matches nothing, so a pattern that backtracks without end cannot hold a thread.

White space is JavaScript's too, for `trim` and for a blank field: tab, line feed, vertical tab, form feed, carriage return, space, U+00A0, U+1680, U+2000 to U+200A, U+2028, U+2029, U+202F, U+205F, U+3000 and U+FEFF. Java's own `trim` and `strip` leave some of them in.

### When validation fails closed

A schema that cannot answer fails the value closed rather than letting it through: a key the datafile lacks, a pattern that does not compile, a mutation that cannot be applied, a rule from a newer release, a limit with no value and a check that throws. Each reports a diagnostic, and the value fails with the issue [Read the issues](#read-the-issues) lists for it. A `type` the package does not know fails every value with a `type` issue. `required` lists keys that must be there whatever `properties` holds, so an object with `additionalProperties` only, or no `properties` at all, still reports each missing key. A field handle for a field the schema lacks reports its `schemaNotFound` issue, with `field`, and no `schema_not_found` diagnostic, which is for a schema the datafile lacks.

#### Schema diagnostics

A schemas instance reports through the same [diagnostics](#diagnostics), so a schema that fails values closed shows up where flags' errors do:

| Code                         | Reported when                                                                                                                                     |
| ---------------------------- | ------------------------------------------------------------------------------------------------------------------------------------------------- |
| `schema_not_found`           | A key the datafile does not have is validated, at `WARN`                                                                                          |
| `schema_pattern_unsupported` | A pattern does not compile                                                                                                                        |
| `schema_mutation_error`      | A mutation cannot be applied, or its path reaches nothing, with the error in `originalError`                                                      |
| `schema_reference_depth`     | A value nests a schema's references to itself more than 128 deep                                                                                  |
| `schema_check_error`         | A [check in code](#check-in-code) or a lookup fails, with its error                                                                               |
| `schema_read_missing`        | A [limit read from elsewhere](https://featurevisor.com/docs/schemas/mutations/#read-limits-from-elsewhere) has no value, and no `ifMissing`       |
| `schema_read_invalid`        | A limit reads a value it cannot use, such as text for a `maximum`                                                                                 |
| `schema_keyword_unsupported` | The schema has a rule or a `format` this release of the package does not know, or conditions the SDK cannot read                                  |
| `schema_read_skipped`        | `ifMissing: skip` let a value pass without its limit, at `DEBUG`                                                                                  |

Each but the last fails the value closed, with the issue [Read the issues](#read-the-issues) lists for it. They are reported once until the next datafile, for each schema and what went wrong in it. `schema_read_skipped` is reported every time, so telemetry can count what passed without its limit. `schema_pattern_unsupported` holds only the `pattern` and is reported once for each pattern. `details` holds `schemaKey` and what applies, such as `keyword`, `read`, `check` or `path`.

A limit looked up by another field waits while that field has no value, null included, since the form is not filled in yet: the limit is left out and nothing is reported, unless its `ifMissing` gives a `value`, which is used. A key the table lacks without `ifMissing` still fails closed with `schema_read_missing`.

## Close

`close()` removes event listeners and closes modules, on the instance and on a child:

```java
f.close();
```

## OpenFeature

The OpenFeature provider is published as a separate artifact. Applications that use only `com.featurevisor:featurevisor-java` receive no provider classes or OpenFeature dependency.

Add the provider with the same version as the Featurevisor Java SDK:

```xml
<dependency>
  <groupId>com.featurevisor</groupId>
  <artifactId>featurevisor-openfeature</artifactId>
  <version>5.4.0</version>
</dependency>
```

The provider artifact depends on the matching Featurevisor Java SDK and the official OpenFeature Java SDK 1.23.0, so no additional dependency is required. Both retain Java 11 as the minimum runtime.

```java
import com.featurevisor.openfeature.FeaturevisorOpenFeatureProvider;
import com.featurevisor.sdk.Featurevisor;
import dev.openfeature.sdk.ImmutableContext;
import dev.openfeature.sdk.OpenFeatureAPI;

var provider = new FeaturevisorOpenFeatureProvider(
    new Featurevisor.FeaturevisorOptions().datafile(datafileContent)
);

var api = OpenFeatureAPI.getInstance();
api.setProviderAndWait(provider);

var client = api.getClient();
boolean enabled = client.getBooleanValue("checkout", false, new ImmutableContext("user-4"));
```

Use `checkout` for a flag, `checkout:variation` for its variation, `buyButton:label` for a feature variable, and `variable:supportEmail` for a global variable. Boolean variables use the boolean resolver. Lists, structures, and JSON variables use the object resolver.

OpenFeature's targeting key maps to `userId` by default. `targetingKeyField`, `keySeparator`, `variationKey`, and `globalVariablePrefix` on `FeaturevisorOpenFeatureProvider.Options` can customize the mapping. The global variable prefix defaults to `variable` and cannot contain the configured separator.

Reuse an existing Featurevisor instance:

```java
Featurevisor featurevisor = Featurevisor.createFeaturevisor(featurevisorOptions);
var provider = new FeaturevisorOpenFeatureProvider(featurevisor);
```

The caller owns an instance passed this way. Provider shutdown does not close it. Call `featurevisor.close()` when every consumer is finished with it. When the provider creates the instance from options, the provider owns and closes it. If both are configured, the existing instance takes precedence.

An invalid initial datafile in an owned instance fails `setProviderAndWait` with a parse error, independently of the diagnostic log level. Valid updates clear the error and emit readiness. Supplied diagnostic callbacks and module setup remain unchanged, and shutdown closes only an owned instance.

Composed values map to `TARGETING_MATCH` without additional JSON decoding. Unmet root conditions map to `DISABLED`. Ordinary null values retain the provider default policy.

See the [OpenFeature provider guide](https://featurevisor.com/docs/sdks/openfeature/) for resolution reasons, errors, metadata, tracking, lifecycle, and providers for other languages.

## CLI usage

Compile the CLI module from this SDK repository:

```bash
mvn -pl featurevisor-sdk compile
```

The native test runner requires Node.js 24 or later. Install the Node.js CLI in your Featurevisor project:

```bash
npm install --save-dev @featurevisor/cli@^4.0.0
```

Project parsing and datafile generation use `npx featurevisor`. Evaluations run through this Java SDK. The SDK runtime has no Node.js dependency. All three commands accept repeated `--target=<target>` options.

Use the Node.js CLI directly for authoring commands such as `init`, `lint`, `build` and `list`. Native commands delegate project parsing, test expansion and datafile generation to Node.js, then evaluate the results with this SDK.

Options use kebab case, such as `--project-directory-path`. The camelCase forms from earlier releases still work, and `--root-directory-path` is an alias for `--project-directory-path`. Pass values as `--name=value` or `--name value`. Repeat `--target` to select several targets in order. Run `<command> --help` to list every option.

`--n` and `-n` accept both value forms. Repeat `--populate-uuid` for multiple context attributes. Quote JSON and paths containing spaces.

### Test

```bash
mvn -q install -DskipTests
mvn -q -pl featurevisor-schemas exec:java -Dexec.mainClass=com.featurevisor.cli.CLI \
  -Dexec.args="test --project-directory-path=/path/to/featurevisor-project --only-failures"
```

Running from `featurevisor-schemas` puts the [schemas](#schemas) artifact beside the SDK, so schema specs validate their values as the JavaScript CLI does. From `featurevisor-sdk` alone the other specs run as before, and each schema spec case fails asking for `featurevisor-schemas`. A schema assertion can give `stickyFeatures` and `stickyVariables`, which the flags and variables its conditions and limits read take in place of their own, and `expectedConstraints`, the [constraints](#read-constraints-and-choices) a field has for the value, such as `{ path: [taxId], required: true }` or `{ path: [invites], minItems: 2 }`. Only the members it names are compared, and one the handle lacks is absent, not defaulted. `expectedExcluded` lists the fields the view of the value leaves out, as paths, such as `[[taxId], [invites, 0, name]]`. Every field listed must be excluded and no other, in any order, and `[]` expects none. A spec that `featurevisor lint` refuses fails each of its cases with the refusals that belong to that case, the spec's own and those under its assertion, without building anything for it, and the other specs run. A path in `expectedConstraints` or `expectedExcluded` is a list of keys and indexes, so a key that holds a dot is a key.

See [Testing](https://featurevisor.com/docs/testing/) for authoring specs and [Checks](https://featurevisor.com/docs/testing/#checks) for check syntax and operators.

Segment specs and checks evaluate ordinary SDK gates with the selected datafile, context, fixed bucket and isolated sticky state. Compiled execution definitions restore missing segments. Existing Target segment specializations remain authoritative. Attribute only segment chains can omit the environment, while segments depending on features or variables require the selected datafile. All transitive root and child check references are preflighted before getters. Synthetic segment gates do not count towards coverage.

Useful test options:

- `--key-pattern=<pattern>` and `--assertion-pattern=<pattern>` filter tests.
- `--entity-type=scenario` selects scenarios, and `--entity-type=schema` schema specs. `--set=<set>` selects one project set. Omitting `--set` runs all sets.
- `--case=<id>` reruns one expanded case. Copy the opaque ID or rerun command from a failure report.
- `--json --pretty` produces an indented JSON report.
- `--coverage` reports observed rule and override selections. `--uncovered` lists features and global variables without associated specs.
- `--only-failures`, `--quiet`, `--verbose` and `--show-datafile` control diagnostic output.

JSON rerun arguments use `argumentEncoding: maven-exec`. Pass the shell quoted native argument list as one `-Dexec.args` value, or copy the printed rerun command.

### Benchmark

The examples below use a project without environments. Add `--environment=<name>` if your project configures environments. In a sets project, omit `--set` to run every set or pass `--set=<name>`. Repeat `--target=<key>` to evaluate specific target datafiles. The Node.js CLI validates these options and builds the datafiles. Java evaluates them. Replace `checkout` with a feature defined in your project.

```bash
mvn -q -pl featurevisor-sdk exec:java -Dexec.mainClass=com.featurevisor.cli.CLI \
  -Dexec.args="benchmark --project-directory-path=/path/to/featurevisor-project --feature=checkout --context='{\"country\":\"nl\"}' --n=1000"
```

Use `--variation` for a variation or `--variable=<key>` for a feature variable. Omit `--feature` to benchmark a global variable. Do not combine `--variation` with `--variable`. See [Benchmarking](https://featurevisor.com/docs/cli/#benchmarking).

### Assess distribution

```bash
mvn -q -pl featurevisor-sdk exec:java -Dexec.mainClass=com.featurevisor.cli.CLI \
  -Dexec.args="assess-distribution --project-directory-path=/path/to/featurevisor-project --feature=checkout --populate-uuid=userId --n=1000"
```

The Java CLI also accepts `--variation` or `--variable=<key>` to assess a variation or feature variable instead of the enabled state. These selectors are specific to this runner and are not supported by the Node.js `assess-distribution` command. Repeat `--populate-uuid=<key>` to generate UUID values for multiple context attributes. See [Assess distribution](https://featurevisor.com/docs/cli/#assess-distribution).

## GitHub repositories

- SDK: [featurevisor/featurevisor-java](https://github.com/featurevisor/featurevisor-java)
- Example application: [featurevisor/featurevisor-example-java](https://github.com/featurevisor/featurevisor-example-java)
- Kotlin Android example application: [featurevisor/featurevisor-example-android](https://github.com/featurevisor/featurevisor-example-android)

<!-- FEATUREVISOR_DOCS_END -->

<a id="getting-aggregate-evaluations"></a>

<a id="getting-evaluations"></a>

The aggregate evaluation reference has moved to [Evaluate everything at once](#evaluate-everything-at-once).

<a id="sticky-features-and-variables"></a>

<a id="sticky"></a>

The sticky state reference has moved to [Sticky values](#sticky-values).

## Development of this package

### Setting up

Clone the repository, and install the dependencies using [Maven](https://maven.apache.org/):

```bash
$ mvn install
```

### Running tests

```bash
$ mvn test
```

Compile the actual initialization snippet for Java 11 and execute it with an isolated local datafile:

```bash
mvn -Dmaven.test.skip=true package
bash scripts/test-readme-initialization.sh
```

The README check also covers missing files and invalid JSON. CI runs it on both configured JDKs. Pass `--offline` to reuse cached Maven dependencies locally.

To check runtime command selection against an already built Node.js monorepo:

```bash
mvn -pl featurevisor-sdk test-compile dependency:build-classpath -Dmdep.outputFile=target/runtime-classpath.txt
node scripts/test-runtime-commands.mjs ../featurevisor java \
  -cp "featurevisor-sdk/target/classes:$(cat featurevisor-sdk/target/runtime-classpath.txt)" \
  com.featurevisor.cli.CLI
bash scripts/test-release.sh 5.4.0
```

These checks create temporary flat, environment and sets projects without changing the monorepo or downloading packages. The classpath command above uses the POSIX `:` separator.

The repository is a Maven reactor with three published libraries:

- `com.featurevisor:featurevisor-java`
- `com.featurevisor:featurevisor-schemas`
- `com.featurevisor:featurevisor-openfeature`

Every installation example in this README must match the release version, whichever artifact it installs.

To verify their published JAR and POM boundaries locally:

```bash
$ make verify-artifacts
```

### Releasing

The SDK, schemas, provider and parent POM share version `5.4.0`. Before tagging, run `bash scripts/verify-release.sh v5.4.0` to check the Maven revision, CLI and every README installation example.

1. Merge the release changes into `main`.
2. Tag the release with a `v` prefix, such as `vX.Y.Z`, and push the tag.
3. GitHub Actions verifies and publishes the parent POM, Java SDK, schemas and OpenFeature provider to [GitHub Packages](https://github.com/orgs/featurevisor/packages?repo_name=featurevisor-java).
4. Create the corresponding [GitHub release](https://github.com/featurevisor/featurevisor-java/releases).

Each release's notes are in [RELEASE_NOTES.md](RELEASE_NOTES.md).

## License

MIT © [Fahad Heylaal](https://fahad19.com)
