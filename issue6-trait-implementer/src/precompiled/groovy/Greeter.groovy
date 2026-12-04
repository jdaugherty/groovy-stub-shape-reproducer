trait Greeter {
    String greeting = 'hello'

    String greet(String name) { "$greeting $name" }

    abstract String name()
}
