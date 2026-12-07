package com.evolveum.polygon.connector.msgraphapi;

import org.identityconnectors.framework.common.exceptions.InvalidAttributeValueException;
import org.identityconnectors.framework.common.exceptions.PermissionDeniedException;
import org.identityconnectors.framework.common.objects.*;
import org.identityconnectors.framework.common.objects.filter.EqualsFilter;
import org.identityconnectors.framework.common.objects.filter.Filter;
import org.json.JSONArray;
import org.json.JSONObject;

import java.util.ArrayList;
import java.util.List;
import java.util.function.Supplier;

/**
 * Read-only object class for Microsoft Entra agent identities.
 * <p>
 * An agent identity is a kind of service principal. Its sponsors (business accountability, users or groups) are
 * read together with the agent through {@code $expand}; its owners (technical administrators, users or service
 * principals) are read with an extra request per agent, only when they are asked for.
 * <p>
 * Reading agents needs the application permission {@code AgentIdentity.Read.All}; {@code Directory.Read.All}
 * is not enough.
 */
public class AgentIdentityProcessing extends ObjectProcessing {

    public static final String OBJECT_CLASS_NAME = "AgentIdentity";
    public static final ObjectClass OBJECT_CLASS = new ObjectClass(OBJECT_CLASS_NAME);

    static final String SERVICE_PRINCIPALS = "/servicePrincipals";
    static final String AGENT_IDENTITY_CAST = "microsoft.graph.agentIdentity";
    static final String AGENT_IDENTITIES = SERVICE_PRINCIPALS + "/" + AGENT_IDENTITY_CAST;

    static final String REQUIRED_PERMISSION = "AgentIdentity.Read.All";

    public static final String ATTR_ID = "id";
    public static final String ATTR_DISPLAY_NAME = "displayName";
    public static final String ATTR_ACCOUNT_ENABLED = "accountEnabled";
    public static final String ATTR_AGENT_IDENTITY_BLUEPRINT_ID = "agentIdentityBlueprintId";
    public static final String ATTR_CREATED_BY_APP_ID = "createdByAppId";
    public static final String ATTR_CREATED_DATE_TIME = "createdDateTime";
    public static final String ATTR_SERVICE_PRINCIPAL_TYPE = "servicePrincipalType";
    public static final String ATTR_TAGS = "tags";
    public static final String ATTR_DISABLED_BY_MICROSOFT_STATUS = "disabledByMicrosoftStatus";

    // Relationships. Graph returns sponsors and owners as mixed collections of directory objects, which are
    // split by type here, so that each attribute holds references to a single kind of object.
    public static final String ATTR_SPONSORS = "sponsors";
    public static final String ATTR_SPONSOR_GROUPS = "sponsorGroups";
    public static final String ATTR_OWNERS = "owners";
    public static final String ATTR_OWNER_SERVICE_PRINCIPALS = "ownerServicePrincipals";

    private static final String ODATA_TYPE = "@odata.type";
    static final String TYPE_USER = "#microsoft.graph.user";
    static final String TYPE_GROUP = "#microsoft.graph.group";

    // Graph returns at most 20 related directory objects through $expand; a full page means there may be more.
    static final int EXPAND_LIMIT = 20;

    private static final String SELECTOR = selector(
            ATTR_ID,
            ATTR_DISPLAY_NAME,
            ATTR_ACCOUNT_ENABLED,
            ATTR_AGENT_IDENTITY_BLUEPRINT_ID,
            ATTR_CREATED_BY_APP_ID,
            ATTR_CREATED_DATE_TIME,
            ATTR_SERVICE_PRINCIPAL_TYPE,
            ATTR_TAGS,
            ATTR_DISABLED_BY_MICROSOFT_STATUS
    );
    static final String QUERY = SELECTOR + "&$expand=" + ATTR_SPONSORS;

    public AgentIdentityProcessing(GraphEndpoint graphEndpoint) {
        super(graphEndpoint, ICFPostMapper.builder().build());
    }

    public void buildAgentIdentityObjectClass(SchemaBuilder schemaBuilder) {
        schemaBuilder.defineObjectClass(objectClassInfo());
    }

    @Override
    protected String type() {
        return OBJECT_CLASS_NAME;
    }

    @Override
    protected ObjectClassInfo objectClassInfo() {
        ObjectClassInfoBuilder builder = new ObjectClassInfoBuilder();
        builder.setType(type());
        builder.setDescription("Microsoft Entra agent identity");

        // icfs:uid is the agent id, icfs:name its display name (not unique)
        builder.addAttributeInfo(readOnly(ATTR_ID, String.class).build());
        builder.addAttributeInfo(readOnly(ATTR_ACCOUNT_ENABLED, Boolean.class).build());
        builder.addAttributeInfo(readOnly(ATTR_AGENT_IDENTITY_BLUEPRINT_ID, String.class).build());
        builder.addAttributeInfo(readOnly(ATTR_CREATED_BY_APP_ID, String.class).build());
        builder.addAttributeInfo(readOnly(ATTR_CREATED_DATE_TIME, String.class).build());
        builder.addAttributeInfo(readOnly(ATTR_SERVICE_PRINCIPAL_TYPE, String.class).build());
        builder.addAttributeInfo(readOnly(ATTR_TAGS, String.class).setMultiValued(true).build());
        builder.addAttributeInfo(readOnly(ATTR_DISABLED_BY_MICROSOFT_STATUS, String.class).build());

        builder.addAttributeInfo(readOnly(ATTR_SPONSORS, String.class).setMultiValued(true).build());
        builder.addAttributeInfo(readOnly(ATTR_SPONSOR_GROUPS, String.class).setMultiValued(true).build());
        // Graph expands only one relationship per request ("Only one property can be expanded in a single
        // query"), and that one is sponsors. Owners therefore cost an extra request per agent and are read only
        // when asked for.
        builder.addAttributeInfo(readOnly(ATTR_OWNERS, String.class).setMultiValued(true)
                .setReturnedByDefault(false).build());
        builder.addAttributeInfo(readOnly(ATTR_OWNER_SERVICE_PRINCIPALS, String.class).setMultiValued(true)
                .setReturnedByDefault(false).build());

        return builder.build();
    }

    private static AttributeInfoBuilder readOnly(String name, Class<?> type) {
        return new AttributeInfoBuilder(name)
                .setType(type)
                .setCreateable(false)
                .setUpdateable(false)
                .setReadable(true);
    }

    public void executeQueryForAgentIdentity(Filter query, ResultsHandler handler, OperationOptions options) {
        LOG.info("executeQueryForAgentIdentity() Query: {0}", query);
        final String filter = toGraphFilter(query);
        final String customQuery = filter == null ? QUERY : QUERY + "&$filter=" + filter;

        withPermissionHint(() -> {
            getGraphEndpoint().executeListRequest(AGENT_IDENTITIES, customQuery, options, true,
                    createJSONObjectHandler(handler));
            return null;
        });
    }

    /**
     * Translates the supported ConnId filters to a Graph {@code $filter} expression; {@code null} means "list all".
     * Anything else is rejected rather than ignored, because ignoring it would return objects that don't match.
     */
    static String toGraphFilter(Filter query) {
        if (query == null) {
            return null;
        }
        if (query instanceof EqualsFilter) {
            final Attribute attr = ((EqualsFilter) query).getAttribute();
            final String attrName = attr.getName();
            final String value = AttributeUtil.getAsStringValue(attr);

            final String graphAttr;
            if (Uid.NAME.equals(attrName) || ATTR_ID.equals(attrName)) {
                graphAttr = ATTR_ID;
            } else if (Name.NAME.equals(attrName) || ATTR_DISPLAY_NAME.equals(attrName)) {
                graphAttr = ATTR_DISPLAY_NAME;
            } else if (ATTR_AGENT_IDENTITY_BLUEPRINT_ID.equals(attrName)) {
                graphAttr = ATTR_AGENT_IDENTITY_BLUEPRINT_ID;
            } else {
                throw new InvalidAttributeValueException("Searching agent identities by '" + attrName
                        + "' is not supported. Supported: equality on __UID__, __NAME__, " + ATTR_ID + ", "
                        + ATTR_DISPLAY_NAME + ", " + ATTR_AGENT_IDENTITY_BLUEPRINT_ID + ".");
            }
            if (value == null) {
                throw new InvalidAttributeValueException("No value given for '" + attrName + "' in query: " + query);
            }
            return graphAttr + " eq " + literal(value);
        }
        throw new InvalidAttributeValueException("Unsupported filter for agent identities: " + query
                + ". Only an equality filter on __UID__, __NAME__, " + ATTR_ID + ", " + ATTR_DISPLAY_NAME + " or "
                + ATTR_AGENT_IDENTITY_BLUEPRINT_ID + " is supported.");
    }

    private static String literal(String value) {
        return "'" + value.replace("'", "''") + "'";
    }

    @Override
    protected boolean handleJSONObject(OperationOptions options, JSONObject agent, ResultsHandler handler) {
        final String id = agent.getString(ATTR_ID);

        final JSONArray sponsors = readSponsors(agent, id);

        JSONArray owners = null;
        if (shouldSaturate(options, OBJECT_CLASS_NAME, ATTR_OWNERS)
                || shouldSaturate(options, OBJECT_CLASS_NAME, ATTR_OWNER_SERVICE_PRINCIPALS)) {
            owners = withPermissionHint(() -> getGraphEndpoint().executeListRequest(
                    SERVICE_PRINCIPALS + "/" + id + "/" + ATTR_OWNERS, "$select=" + ATTR_ID, null, true));
        }

        final ConnectorObjectBuilder builder = toConnectorObjectBuilder(agent, sponsors, owners);
        incompleteIfNecessary(options, OBJECT_CLASS_NAME, ATTR_OWNERS, builder);
        incompleteIfNecessary(options, OBJECT_CLASS_NAME, ATTR_OWNER_SERVICE_PRINCIPALS, builder);

        final ConnectorObject connectorObject = builder.build();
        LOG.ok("handleJSONObject, agent identity: {0}, connectorObject: {1}", id, connectorObject);
        return handler.handle(connectorObject);
    }

    private JSONArray readSponsors(JSONObject agent, String id) {
        final JSONArray expanded = agent.optJSONArray(ATTR_SPONSORS);
        if (expanded != null && expanded.length() < EXPAND_LIMIT) {
            return expanded;
        }
        // Either $expand returned a full page, so there may be more sponsors, or no the sponsors field is missing.
        return withPermissionHint(() -> getGraphEndpoint().executeListRequest(
                agentIdentityPath(id) + "/" + ATTR_SPONSORS, "$select=" + ATTR_ID, null, true));
    }

    static String agentIdentityPath(String id) {
        return SERVICE_PRINCIPALS + "/" + id + "/" + AGENT_IDENTITY_CAST;
    }

    ConnectorObjectBuilder toConnectorObjectBuilder(JSONObject agent, JSONArray sponsors, JSONArray owners) {
        final ConnectorObjectBuilder builder = new ConnectorObjectBuilder();
        builder.setObjectClass(OBJECT_CLASS);

        final String id = getUIDIfExists(agent, ATTR_ID, builder);
        final String displayName = agent.optString(ATTR_DISPLAY_NAME, null);
        builder.setName(displayName == null || displayName.isEmpty() ? id : displayName);

        getIfExists(agent, ATTR_ID, String.class, builder);
        getIfExists(agent, ATTR_DISPLAY_NAME, String.class, builder);
        getIfExists(agent, ATTR_ACCOUNT_ENABLED, Boolean.class, builder);
        getIfExists(agent, ATTR_AGENT_IDENTITY_BLUEPRINT_ID, String.class, builder);
        getIfExists(agent, ATTR_CREATED_BY_APP_ID, String.class, builder);
        getIfExists(agent, ATTR_CREATED_DATE_TIME, String.class, builder);
        getIfExists(agent, ATTR_SERVICE_PRINCIPAL_TYPE, String.class, builder);
        getMultiIfExists(agent, ATTR_TAGS, builder);
        getIfExists(agent, ATTR_DISABLED_BY_MICROSOFT_STATUS, String.class, builder);

        if (sponsors != null) {
            builder.addAttribute(ATTR_SPONSORS, idsOfType(sponsors, true, TYPE_USER));
            builder.addAttribute(ATTR_SPONSOR_GROUPS, idsOfType(sponsors, true, TYPE_GROUP));
        }
        if (owners != null) {
            builder.addAttribute(ATTR_OWNERS, idsOfType(owners, true, TYPE_USER));
            // Owners that aren't users are service principals, agents among them
            builder.addAttribute(ATTR_OWNER_SERVICE_PRINCIPALS, idsOfType(owners, false, TYPE_USER));
        }
        return builder;
    }

    /**
     * Ids of the directory objects whose {@code @odata.type} is (or, with {@code matching} false, isn't) the given
     * type.
     */
    static List<Object> idsOfType(JSONArray directoryObjects, boolean matching, String type) {
        final List<Object> ids = new ArrayList<>();
        for (int i = 0; i < directoryObjects.length(); i++) {
            final JSONObject object = directoryObjects.optJSONObject(i);
            if (object == null || !object.has(ATTR_ID)) {
                continue;
            }
            if (type.equals(object.optString(ODATA_TYPE, null)) == matching) {
                ids.add(object.getString(ATTR_ID));
            }
        }
        return ids;
    }

    private static <T> T withPermissionHint(Supplier<T> call) {
        try {
            return call.get();
        } catch (PermissionDeniedException e) {
            throw new PermissionDeniedException("Reading Entra agent identities requires the Microsoft Graph "
                    + "application permission " + REQUIRED_PERMISSION + " (Directory.Read.All is not enough). "
                    + e.getMessage(), e);
        }
    }

    public String getNameAttribute() {
        return ATTR_DISPLAY_NAME;
    }

    public String getUIDAttribute() {
        return ATTR_ID;
    }
}
