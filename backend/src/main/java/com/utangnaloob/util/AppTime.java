package com.utangnaloob.util;

import java.time.LocalDate;
import java.time.ZoneId;

/**
 * Business dates (due dates, overdue checks, penalties) follow Philippine time (FR-023), whatever
 * time zone the server runs in. On a UTC host LocalDate.now() would be a day behind until 08:00 PHT.
 */
public final class AppTime {

    public static final ZoneId MANILA = ZoneId.of("Asia/Manila");

    private AppTime() {
    }

    public static LocalDate today() {
        return LocalDate.now(MANILA);
    }
}
