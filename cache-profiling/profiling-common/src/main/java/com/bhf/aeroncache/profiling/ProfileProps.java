package com.bhf.aeroncache.profiling;

/**
 * Reads {@code -Pprofile.*} run parameters (forwarded as system properties by the module build) with
 * defaults. Blank values are treated as "unset" so an empty dispatch input falls back to the default.
 * The profiling analogue of the soak suites' {@code SoakProps}.
 */
public final class ProfileProps {

    private ProfileProps() {
    }

    /** A string property, or {@code dflt} (which may be {@code null}) when unset or blank. */
    public static String str(String name, String dflt) {
        var raw = System.getProperty(name);
        return (raw == null || raw.isBlank()) ? dflt : raw.trim();
    }

    public static long longProp(String name, long dflt) {
        var raw = System.getProperty(name);
        return (raw == null || raw.isBlank()) ? dflt : Long.parseLong(raw.trim());
    }

    public static int intProp(String name, int dflt) {
        var raw = System.getProperty(name);
        return (raw == null || raw.isBlank()) ? dflt : Integer.parseInt(raw.trim());
    }

    public static boolean boolProp(String name, boolean dflt) {
        var raw = System.getProperty(name);
        return (raw == null || raw.isBlank()) ? dflt : Boolean.parseBoolean(raw.trim());
    }

    public static double doubleProp(String name, double dflt) {
        var raw = System.getProperty(name);
        return (raw == null || raw.isBlank()) ? dflt : Double.parseDouble(raw.trim());
    }
}
