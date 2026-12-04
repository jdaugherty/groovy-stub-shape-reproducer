import org.gradle.api.GradleException

import java.util.spi.ToolProvider

/**
 * Reads class files with javap, so that a class compiled by groovyc and the class javac compiles from its stub are
 * described the same way.
 */
class ClassFiles {

    static String javap(File classesDir, String className, String... options) {
        StringWriter out = new StringWriter()
        PrintWriter writer = new PrintWriter(out)
        ToolProvider javap = ToolProvider.findFirst('javap').orElseThrow { new GradleException('javap not found: run Gradle on a JDK') }
        int status = javap.run(writer, writer, (options.toList() + ['-cp', classesDir.path, className]) as String[])
        writer.flush()
        if (status != 0) {
            throw new GradleException("javap ${className} failed:\n${out}")
        }
        return out.toString()
    }

    /**
     * The methods and constructors a class declares, as name(parameter descriptors), without private methods and
     * without the members Groovy adds for itself, whose names contain a '$'.
     */
    static Set<String> methods(File classesDir, String className) {
        return members(classesDir, className).findAll { it.contains('(') }
    }

    /** What the stub of a class declares that the class does not, and the other way round. */
    static List<String> methodDifferences(File classesDir, File stubClassesDir, String className) {
        Set<String> declared = methods(classesDir, className)
        Set<String> stub = methods(stubClassesDir, className)
        List<String> problems = []
        if (declared - stub) {
            problems << "the stub of ${className} does not declare ${declared - stub}".toString()
        }
        if (stub - declared) {
            problems << "the stub of ${className} declares ${stub - declared}, which the class does not".toString()
        }
        return problems
    }

    /** The fields a class declares, by name. */
    static Set<String> fields(File classesDir, String className) {
        List<String> lines = javap(classesDir, className, '-p', '-s').readLines()
        Set<String> fields = new TreeSet<>()
        lines.eachWithIndex { String line, int i ->
            String next = i + 1 < lines.size() ? lines[i + 1].trim() : ''
            if (next.startsWith('descriptor: ') && !next.startsWith('descriptor: (')) {
                fields << (line.trim() =~ /([\w$]+);$/)[0][1]
            }
        }
        return fields
    }

    private static Set<String> members(File classesDir, String className) {
        List<String> lines = javap(classesDir, className, '-p', '-s').readLines()
        String simpleName = className.tokenize('.').last()
        Set<String> members = new TreeSet<>()
        lines.eachWithIndex { String line, int i ->
            String next = i + 1 < lines.size() ? lines[i + 1].trim() : ''
            if (next.startsWith('descriptor: (') && !line.trim().startsWith('static {}')) {
                String signature = line.trim()
                String name = (signature =~ /([\w$.]+)\(/)[0][1].tokenize('.').last()
                boolean constructor = name == simpleName
                if (!name.contains('$') && (constructor || !signature.startsWith('private '))) {
                    String parameters = next.substring('descriptor: '.length(), next.indexOf(')') + 1)
                    members << (constructor ? '<init>' : name) + parameters
                }
            }
        }
        return members
    }

    /** The entries of the InnerClasses attribute, as javap describes them, without constant pool indexes. */
    static List<String> innerClasses(File classesDir, String className) {
        List<String> lines = javap(classesDir, className, '-v').readLines()
        int start = lines.findIndexOf { it.trim() == 'InnerClasses:' }
        if (start < 0) {
            return []
        }
        List<String> entries = []
        for (String line : lines.drop(start + 1)) {
            if (!line.startsWith(' ') || !line.contains('//')) {
                break
            }
            entries << line.substring(line.indexOf('//') + 2).trim()
        }
        return entries
    }

    /** The constant pool, one entry per line, as type and value without indexes. */
    static List<String> constantPool(File classesDir, String className) {
        List<String> lines = javap(classesDir, className, '-v').readLines()
        int start = lines.findIndexOf { it.trim() == 'Constant pool:' }
        List<String> entries = []
        for (String line : lines.drop(start + 1)) {
            def match = line =~ /^\s+#\d+ = (\w+)\s+(.*)$/
            if (!match.find()) {
                break
            }
            String value = match.group(2)
            entries << match.group(1) + ' ' + (value.contains('//') ? value.substring(value.indexOf('//') + 2).trim() : value.trim())
        }
        return entries
    }

    static void verify(String issue, String expectation, List<String> problems) {
        if (problems) {
            throw new GradleException("${issue}: expected ${expectation}, but:\n  " + problems.join('\n  '))
        }
        println "${issue}: holds: ${expectation}"
    }
}
