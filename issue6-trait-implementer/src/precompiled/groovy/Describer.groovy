trait Describer {
    static String tag = 'item'

    private String secret() { 'secret' }

    String describe() { "$tag ${secret()}" }
}
