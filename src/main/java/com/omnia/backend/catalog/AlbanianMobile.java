package com.omnia.backend.catalog;

import java.util.regex.Matcher;
import java.util.regex.Pattern;

/** Albanian mobile numbers (067, 068, 069), written the ways people write them, as +3556XXXXXXXX. */
public final class AlbanianMobile {

    private static final Pattern MOBILE = Pattern.compile("^(?:(?:\\+|00)?355)?0?(6[789][0-9]{7})$");
    /** 069 000 0000 and the like: the right shape, but nobody's number. */
    private static final Pattern ONE_DIGIT = Pattern.compile("^6[789]([0-9])\\1{6}$");

    private AlbanianMobile() {
    }

    /** The number as +3556XXXXXXXX, or null when it is not an Albanian mobile number. */
    public static String normalize(String phone) {
        if (phone == null) return null;
        Matcher m = MOBILE.matcher(phone.replaceAll("[\\s().\\-/]", ""));
        if (!m.matches() || ONE_DIGIT.matcher(m.group(1)).matches()) return null;
        return "+355" + m.group(1);
    }
}
