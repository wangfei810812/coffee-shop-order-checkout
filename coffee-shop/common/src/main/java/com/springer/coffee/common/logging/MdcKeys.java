package com.springer.coffee.common.logging;

/** Stable MDC field names shared by every module that emits logs. */
public final class MdcKeys {

    public static final String REQUEST_ID = "requestId";
    public static final String ORDER_ID = "orderId";
    public static final String IDEM_SCOPE = "idemScope";
    public static final String IDEM_KEY = "idemKey";

    private MdcKeys() {}
}
