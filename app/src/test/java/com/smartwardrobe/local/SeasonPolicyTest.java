package com.smartwardrobe.local;

import org.junit.Test;
import static org.junit.Assert.*;

public class SeasonPolicyTest {
    @Test public void cacheIsFreshOnlyBeforeTwentyFourHours() {
        long fetched = 1_000_000;
        assertTrue(SeasonPolicy.fresh(fetched, fetched));
        assertTrue(SeasonPolicy.fresh(fetched, fetched + SeasonPolicy.CACHE_MS - 1));
        assertFalse(SeasonPolicy.fresh(fetched, fetched + SeasonPolicy.CACHE_MS));
        assertFalse(SeasonPolicy.fresh(fetched, fetched - 1));
        assertFalse(SeasonPolicy.fresh(0, fetched));
    }
}
