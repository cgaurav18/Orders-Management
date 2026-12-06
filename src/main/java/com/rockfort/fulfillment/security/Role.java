package com.rockfort.fulfillment.security;

/**
 * <ul>
 *   <li>SUPER_ADMIN – platform operator, sees every organization</li>
 *   <li>ORG_ADMIN – manages one organization (warehouses, products, users, API clients)</li>
 *   <li>WAREHOUSE_MANAGER – manages stock and shipments of ONE warehouse</li>
 *   <li>API_CLIENT – a sales channel; may only submit and read its organization's orders</li>
 * </ul>
 */
public enum Role {
    SUPER_ADMIN, ORG_ADMIN, WAREHOUSE_MANAGER, API_CLIENT
}
