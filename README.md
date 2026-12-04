# Groovy joint compilation stub reproducer

In a joint compilation, javac (and any Java annotation processor) sees a Groovy class through the Java stub that
groovyc generates for it. Once the class is compiled, Java code and processors that run later see the class file
instead. Wherever the two differ, the result of a build depends on whether a Groovy class came from source or from a
class file, as it does in incremental builds.

This project shows those differences with stock Gradle joint compilation (`GroovyCompile` with a Java source in the
Groovy source set), no plugins. Each `issueN-*` project states the behaviour that should hold in its `build.gradle` and
checks it in a `verifyIssueN` task, which fails where it does not hold.

## Running

Gradle 9.9.2 (wrapper included) on JDK 17 or later.

```
./gradlew check --continue                                # Groovy 6.0.1, the default
./gradlew check --continue -PgroovyVersion=6.0.0
./gradlew check --continue -PgroovyVersion=4.0.33
./gradlew check --continue -PgroovyVersion=6.0.2-SNAPSHOT # any version installed in the local Maven repository
```

Repositories are Maven Central, then the local Maven repository, so a SNAPSHOT is taken from `~/.m2`
(`./gradlew publishToMavenLocal` in a Groovy checkout puts it there). `./gradlew printGroovyVersion -PgroovyVersion=...`
prints the Groovy jar each project compiled with.

One issue alone: `./gradlew :issue1-equals-stub:verifyIssue1 -PgroovyVersion=...`, and so on.

## How the stub is compared with the class

Every `GroovyCompile` task keeps its stubs (`groovyOptions.keepStubs = true`) in `build/stubs/<task>`. The
`compile<SourceSet>Stubs` tasks compile them with javac into `build/stub-classes/<source set>`, so a stub and the class
groovyc writes are both class files and are read the same way, with `javap` (see `buildSrc`).

Methods and constructors are compared by name and erased parameter types. Private methods are left out (constructors
are kept), and so are the members Groovy adds for itself, whose names contain a `$` (`$getStaticMetaClass`, `$INIT`, ...).
Private fields and parameter names are not compared: stubs do not carry them.

Issues 3, 6 and 7 need a class compiled beforehand. Their projects compile `src/precompiled` first and then compile
`src/main` four ways (`gradle/precompiled.gradle`):

| Source set | Java source in the unit | Classes of `src/precompiled` |
|---|---|---|
| `main` | yes | from class files |
| `together` | yes | in the same compilation unit |
| `groovyOnly` | no | from class files |
| `groovyOnlyTogether` | no | in the same compilation unit |

## Results

JDK 21, Gradle 9.9.2. 6.0.2-SNAPSHOT is the tip of `GROOVY_6_0_X` (6ba22ef43d, 6.0.1 plus 5 commits).

| Check | 4.0.33 | 6.0.0 | 6.0.1 | 6.0.2-SNAPSHOT |
|---|---|---|---|---|
| 1. `verifyIssue1`: the stub declares every method of an `@EqualsAndHashCode` / `@Canonical` class | fails | fails | fails | fails |
| 1. `compileCallsCanEqualGroovy`: Java calling `canEqual` compiles | fails | fails | fails | fails |
| 2. `verifyIssue2`: the stub declares the method a local AST transformation adds | fails | fails | fails | fails |
| 3. `verifyIssue3`: the stub of a subclass is the same with its superclass precompiled or in the unit | fails | fails | fails | fails |
| 5. `verifyIssue5`: the stub declares what `@TupleConstructor`, `@ToString`, `@Delegate`, `@Builder` add | fails | holds | holds | holds |
| 5. `verifyIssue5Enum`: the stub declares the constructor of an enum | fails | fails | fails | fails |
| 6. `verifyIssue6`: a trait implementer has the same `InnerClasses` with the trait precompiled or in the unit | fails | fails | holds | holds |
| 7. `verifyIssue7`: a subclass has the same fields with its superclass precompiled or in the unit (joint) | fails | fails | fails | fails |

What fails, per check:

| Check | 4.0.33 | 6.0.0, 6.0.1, 6.0.2-SNAPSHOT |
|---|---|---|
| 1 | `Widget` stub lacks `canEqual`, `equals`, `hashCode`; `Point` stub lacks `canEqual`, `equals`, `hashCode`, `toString` and both tuple constructors | both stubs lack `canEqual(Object)` |
| 1, Java caller | `Caller.java: error: cannot find symbol` (`canEqual`) | same |
| 2 | stub lacks `hello()` | same |
| 3 | precompiled superclass: stub lacks `getMetaClass()`, `setMetaClass(MetaClass)` | same |
| 5 | stubs lack the tuple constructors, `toString()`, `run()`, `builder()` | holds |
| 5, enum | stub lacks `Color(String, int, int)` and declares `Color(String, int)` | same |
| 6 | precompiled trait: no `InnerClasses` entries for `Greeter$Trait$FieldHelper` and `Greeter$Trait$Helper` (same for `Describer`) | 6.0.0: same; 6.0.1 and later: holds |
| 7 | precompiled superclass: `Child` has no `metaClass` field | same |

## Issue 1: `@EqualsAndHashCode` and `@Canonical` stubs have no `canEqual`

`issue1-equals-stub`: `Widget` (`@EqualsAndHashCode`) and `Point` (`@Canonical`), with a Java source in the unit.

Should hold: the stub declares every method of the compiled class.

Observed: on 6.0.x the stubs declare `equals`, `hashCode` and `toString`, but not `canEqual(Object)`, which the class
has. On 4.0.33 they declare none of them.

Consequence without any processor: `Caller.java` calls `canEqual` on a `Widget`. It compiles against the class file of
`Widget` (in an incremental build, for example), but not against its stub, which is what javac sees when both are
compiled together. This is not part of `check`, because it breaks the build:

```
./gradlew :issue1-equals-stub:compileCallsCanEqualGroovy -PgroovyVersion=6.0.1
Caller.java:4: error: cannot find symbol
        return a.canEqual(b);
```

## Issue 2: a local AST transformation is invisible in the stub

`issue2-local-transform-stub`: `@AddHello class Greeter`. `AddHello` is a local transformation (project `transform`)
that runs at `SEMANTIC_ANALYSIS` and adds `String hello()`.

Should hold: the stub declares `hello()`.

Observed: it does not, on every version. This is by design today: only Groovy's own transformations contribute to
stubs. The question is whether a transformation outside Groovy can register what it adds to the stub, so that
frameworks whose transformations add members (and Java code or processors that use them) see the same type either way.

## Issue 3: the stub of a subclass depends on where its superclass comes from

`issue3-subclass-stub`: `Child extends Base` and `CanonicalChild extends CanonicalBase` (`@Canonical`), with the
superclasses in `src/precompiled`.

Should hold: the stub of a subclass declares the same methods whether its superclass is compiled beforehand or in the
same compilation unit.

Observed, on every version: with the superclass in the same unit, the stub declares `getMetaClass()` and
`setMetaClass(MetaClass)` (and `implements groovy.lang.GroovyObject`); with the superclass precompiled, it declares
neither. `@Canonical` on the superclass makes no difference. The compiled subclass declares neither method in both
cases (it inherits them), so it is the stub generated with the superclass in the unit that differs from the class.
`verifyIssue3` prints the methods of the class and of both stubs.

## Issue 5: transformations and enums in the stub (4.0.x)

`issue5-transform-stubs`: `@TupleConstructor class Person`, `@ToString class Label`, `class Wrapper { @Delegate Runnable
task }`, `@Builder class Config`, and `enum Color { RED(1), GREEN(2); Color(int code) ... }`.

Should hold: the stub declares the methods and constructors of the class.

Observed: on 4.0.33 the stubs lack every member these transformations add. On 6.0.0 and later they have them
(`verifyIssue5` holds). The enum stub still differs on every version: it declares no constructor (javac then gives the
enum the implicit one, `Color(String, int)` in the class file) while the class has `Color(String, int, int)` from
`Color(int code)`.

## Issue 6: a class implementing a precompiled trait

`issue6-trait-implementer`: `trait Greeter` (a property, a method, an abstract method) and `trait Describer` (a static
property, a private method), in `src/precompiled`, implemented by `Person` and `Item`.

Should hold: the implementing class has the same `InnerClasses` entries whether the trait is compiled beforehand or in
the same unit (compared with `javap -v`, without constant pool indexes).

Observed: on 4.0.33 and 6.0.0, with the trait precompiled, the class has no `InnerClasses` entries, where with the
trait in the unit it has entries for `X$Trait$FieldHelper` and `X$Trait$Helper`. This happens with and without a
Java source in the unit. On 6.0.1 and later the entries are the same both ways (`X$Trait$FieldHelper` and
`Traits$TraitBridge`).

The task also reports the constant pool. On 4.0.33 and 6.0.0 it differs by the `InnerClasses` related entries and by
parameter names. On 6.0.1 and later the only difference left is the names of the parameters of the trait methods the
class implements (`param0`, `param1` with the trait precompiled, the source names with the trait in the unit, in the
`LocalVariableTable`). With `groovyOptions.parameters = true` on every compilation the constant pools are identical on
6.0.1.

## Issue 7: a `metaClass` field that only one kind of compilation adds

`issue7-subclass-metaclass-field`: `Child extends Base`, with `Base` in `src/precompiled`.

Should hold: in a joint compilation, `Child` declares the same fields whether `Base` is compiled beforehand or in the
same unit.

Observed, on every version (fields of `Child`, as `verifyIssue7` prints them):

| Compilation | Fields |
|---|---|
| joint, `Base` precompiled | `$staticClassInfo`, `$staticClassInfo$`, `__$stMC`, `own` |
| joint, `Base` in the unit | `$staticClassInfo`, `$staticClassInfo$`, `__$stMC`, `metaClass`, `own` |
| Groovy alone, `Base` precompiled | `$staticClassInfo`, `__$stMC`, `own` |
| Groovy alone, `Base` in the unit | `$staticClassInfo`, `__$stMC`, `own` |

Only the joint compilation with `Base` in the same unit gives `Child` a private `metaClass` field of its own, which its
constructor sets and nothing reads, since `Child` inherits `getMetaClass()` from `Base`. It goes with issue 3: in that compilation the stub
of `Child` declares `getMetaClass()` and `setMetaClass()` itself. The table also shows that `$staticClassInfo$` is only
there in joint compilations.
