package com.evolveum.polygon.connector.msgraphapi;

import org.identityconnectors.framework.common.exceptions.InvalidAttributeValueException;
import org.identityconnectors.framework.common.exceptions.PermissionDeniedException;
import org.identityconnectors.framework.common.objects.*;
import org.identityconnectors.framework.common.objects.filter.Filter;
import org.identityconnectors.framework.common.objects.filter.FilterBuilder;
import org.json.JSONArray;
import org.json.JSONObject;
import org.testng.annotations.Test;

import java.util.*;
import java.util.function.Function;

import static org.testng.AssertJUnit.*;

/**
 * Test case for {@link AgentIdentityProcessing}. The Graph responses are shaped like the ones a Copilot Studio agent
 * returned in a real tenant, with all identifiers replaced.
 */
@Test(groups = "unit")
public class AgentIdentityProcessingTest {

    private static final String AGENT_ID = "00000000-0000-0000-0000-00000000a001";
    private static final String SPONSOR_USER_ID = "00000000-0000-0000-0000-00000000b001";
    private static final String SPONSOR_GROUP_ID = "00000000-0000-0000-0000-00000000c001";
    private static final String OWNER_USER_ID = "00000000-0000-0000-0000-00000000b002";
    private static final String OWNER_SP_ID = "00000000-0000-0000-0000-00000000d001";
    // Public id of the Microsoft Copilot Studio agent identity blueprint
    private static final String COPILOT_STUDIO_BLUEPRINT_ID = "25664c89-cea5-4ab6-b924-a54fd8a19ae0";

    private static JSONObject directoryObject(String type, String id) {
        return new JSONObject().put("@odata.type", type).put("id", id);
    }

    private static JSONObject agent(JSONArray sponsors) {
        JSONObject agent = new JSONObject()
                .put("@odata.type", "#microsoft.graph.agentIdentity")
                .put("id", AGENT_ID)
                .put("displayName", "Test Agent (Microsoft Copilot Studio)")
                .put("accountEnabled", true)
                .put("agentIdentityBlueprintId", COPILOT_STUDIO_BLUEPRINT_ID)
                .put("createdByAppId", COPILOT_STUDIO_BLUEPRINT_ID)
                .put("createdDateTime", "2026-11-18T09:00:00Z")
                .put("servicePrincipalType", "ServiceIdentity")
                .put("tags", new JSONArray())
                .put("disabledByMicrosoftStatus", JSONObject.NULL);
        if (sponsors != null) {
            agent.put("sponsors", sponsors);
        }
        return agent;
    }

    private static JSONArray oneUserOneGroupSponsor() {
        return new JSONArray()
                .put(directoryObject(AgentIdentityProcessing.TYPE_USER, SPONSOR_USER_ID))
                .put(directoryObject(AgentIdentityProcessing.TYPE_GROUP, SPONSOR_GROUP_ID));
    }

    /**
     * Answers list requests from a map of path to response, and records every request it receives.
     */
    private static class RecordingGraphEndpoint extends MockGraphEndpoint {
        final List<String[]> requests = new ArrayList<>();
        final Function<String, JSONArray> responses;

        RecordingGraphEndpoint(Function<String, JSONArray> responses) {
            super(null);
            this.responses = responses;
        }

        @Override
        protected void executeListRequest(String path, String customQuery, OperationOptions options,
                                          boolean paging, ObjectProcessing.JSONObjectHandler handler) {
            requests.add(new String[]{path, customQuery});
            JSONArray response = responses.apply(path);
            if (response == null) {
                throw new AssertionError("Unexpected Graph path: " + path);
            }
            for (int i = 0; i < response.length(); i++) {
                if (!handler.handle(options, response.getJSONObject(i))) {
                    return;
                }
            }
        }
    }

    private static List<ConnectorObject> search(RecordingGraphEndpoint endpoint, Filter filter,
                                                OperationOptions options) {
        List<ConnectorObject> results = new ArrayList<>();
        new AgentIdentityProcessing(endpoint).executeQueryForAgentIdentity(filter, results::add, options);
        return results;
    }

    private static Set<Object> values(ConnectorObject object, String attrName) {
        Attribute attribute = object.getAttributeByName(attrName);
        return attribute == null ? null : new HashSet<>(attribute.getValue());
    }

    @Test
    public void testSchema() {
        Schema schema = new MockGraphEndpoint(null).getSchemaTranslator().getConnIdSchema();
        ObjectClassInfo info = schema.findObjectClassInfo(AgentIdentityProcessing.OBJECT_CLASS_NAME);
        assertNotNull("Agent identity object class is missing", info);
        assertEquals("Microsoft Entra agent identity", info.getDescription());

        Map<String, AttributeInfo> attrs = new HashMap<>();
        info.getAttributeInfo().forEach(a -> attrs.put(a.getName(), a));

        for (String name : new String[]{"accountEnabled", "agentIdentityBlueprintId", "sponsors", "sponsorGroups",
                "owners", "ownerServicePrincipals", "tags"}) {
            AttributeInfo attr = attrs.get(name);
            assertNotNull("Missing attribute " + name, attr);
            assertFalse(name + " must not be creatable", attr.isCreateable());
            assertFalse(name + " must not be updatable", attr.isUpdateable());
        }
        assertEquals(Boolean.class, attrs.get("accountEnabled").getType());
        assertTrue(attrs.get("sponsors").isMultiValued());
        assertTrue(attrs.get("sponsors").isReturnedByDefault());
        assertFalse(attrs.get("owners").isReturnedByDefault());
        assertFalse(attrs.get("ownerServicePrincipals").isReturnedByDefault());
    }

    @Test
    public void testListAllReadsAgentsWithSponsorsInOneRequest() {
        RecordingGraphEndpoint endpoint = new RecordingGraphEndpoint(path ->
                AgentIdentityProcessing.AGENT_IDENTITIES.equals(path)
                        ? new JSONArray().put(agent(oneUserOneGroupSponsor())) : null);

        List<ConnectorObject> results = search(endpoint, null, new OperationOptionsBuilder().build());

        assertEquals(1, endpoint.requests.size());
        assertEquals("/servicePrincipals/microsoft.graph.agentIdentity", endpoint.requests.get(0)[0]);
        String query = endpoint.requests.get(0)[1];
        assertTrue(query, query.contains("$expand=sponsors"));
        assertFalse(query, query.contains("$filter"));

        assertEquals(1, results.size());
        ConnectorObject agent = results.get(0);
        assertEquals(AgentIdentityProcessing.OBJECT_CLASS, agent.getObjectClass());
        assertEquals(AGENT_ID, agent.getUid().getUidValue());
        assertEquals("Test Agent (Microsoft Copilot Studio)", agent.getName().getNameValue());
        assertEquals(Boolean.TRUE, agent.getAttributeByName("accountEnabled").getValue().get(0));
        assertEquals(Collections.singleton(COPILOT_STUDIO_BLUEPRINT_ID), values(agent, "agentIdentityBlueprintId"));
        assertEquals(Collections.singleton("ServiceIdentity"), values(agent, "servicePrincipalType"));
        assertNull("null in Graph must not become a value", agent.getAttributeByName("disabledByMicrosoftStatus"));

        assertEquals(Collections.singleton(SPONSOR_USER_ID), values(agent, "sponsors"));
        assertEquals(Collections.singleton(SPONSOR_GROUP_ID), values(agent, "sponsorGroups"));
        assertNull("owners are not returned by default", agent.getAttributeByName("owners"));
    }

    @Test
    public void testFilterByName() {
        RecordingGraphEndpoint endpoint = new RecordingGraphEndpoint(path -> new JSONArray());

        search(endpoint, FilterBuilder.equalTo(new Name("O'Brien's agent")), new OperationOptionsBuilder().build());

        String query = endpoint.requests.get(0)[1];
        assertTrue(query, query.endsWith("&$filter=displayName eq 'O''Brien''s agent'"));
    }

    @Test
    public void testFilterByUid() {
        RecordingGraphEndpoint endpoint = new RecordingGraphEndpoint(path -> new JSONArray());

        search(endpoint, FilterBuilder.equalTo(new Uid(AGENT_ID)), new OperationOptionsBuilder().build());

        assertEquals("/servicePrincipals/microsoft.graph.agentIdentity", endpoint.requests.get(0)[0]);
        assertTrue(endpoint.requests.get(0)[1].endsWith("&$filter=id eq '" + AGENT_ID + "'"));
    }

    @Test
    public void testFilterByBlueprint() {
        assertEquals("agentIdentityBlueprintId eq '" + COPILOT_STUDIO_BLUEPRINT_ID + "'",
                AgentIdentityProcessing.toGraphFilter(FilterBuilder.equalTo(
                        AttributeBuilder.build("agentIdentityBlueprintId", COPILOT_STUDIO_BLUEPRINT_ID))));
    }

    @Test(expectedExceptions = InvalidAttributeValueException.class)
    public void testUnsupportedAttributeIsRejected() {
        AgentIdentityProcessing.toGraphFilter(FilterBuilder.equalTo(AttributeBuilder.build("tags", "x")));
    }

    @Test(expectedExceptions = InvalidAttributeValueException.class)
    public void testUnsupportedFilterIsRejected() {
        AgentIdentityProcessing.toGraphFilter(FilterBuilder.startsWith(new Name("Test")));
    }

    @Test
    public void testOwnersAreReadWhenRequested() {
        String ownersPath = "/servicePrincipals/" + AGENT_ID + "/owners";
        RecordingGraphEndpoint endpoint = new RecordingGraphEndpoint(path -> {
            if (AgentIdentityProcessing.AGENT_IDENTITIES.equals(path)) {
                return new JSONArray().put(agent(oneUserOneGroupSponsor()));
            }
            if (ownersPath.equals(path)) {
                return new JSONArray()
                        .put(directoryObject(AgentIdentityProcessing.TYPE_USER, OWNER_USER_ID))
                        .put(directoryObject("#microsoft.graph.servicePrincipal", OWNER_SP_ID));
            }
            return null;
        });

        OperationOptions options = new OperationOptionsBuilder()
                .setReturnDefaultAttributes(true)
                .setAttributesToGet("owners", "ownerServicePrincipals")
                .build();
        ConnectorObject agent = search(endpoint, null, options).get(0);

        assertEquals(2, endpoint.requests.size());
        assertEquals(ownersPath, endpoint.requests.get(1)[0]);
        assertEquals(Collections.singleton(OWNER_USER_ID), values(agent, "owners"));
        assertEquals(Collections.singleton(OWNER_SP_ID), values(agent, "ownerServicePrincipals"));
        assertEquals(Collections.singleton(SPONSOR_USER_ID), values(agent, "sponsors"));
    }

    @Test
    public void testAgentWithoutOwnersHasEmptyOwners() {
        RecordingGraphEndpoint endpoint = new RecordingGraphEndpoint(path ->
                AgentIdentityProcessing.AGENT_IDENTITIES.equals(path)
                        ? new JSONArray().put(agent(oneUserOneGroupSponsor())) : new JSONArray());

        OperationOptions options = new OperationOptionsBuilder().setAttributesToGet("owners").build();
        ConnectorObject agent = search(endpoint, null, options).get(0);

        assertEquals(Collections.emptySet(), values(agent, "owners"));
    }

    @Test
    public void testFullExpandPageReadsAllSponsors() {
        JSONArray twenty = new JSONArray();
        for (int i = 0; i < AgentIdentityProcessing.EXPAND_LIMIT; i++) {
            twenty.put(directoryObject(AgentIdentityProcessing.TYPE_USER, String.format("user-%02d", i)));
        }
        JSONArray all = new JSONArray(twenty.toString())
                .put(directoryObject(AgentIdentityProcessing.TYPE_USER, "user-20"));
        String sponsorsPath = "/servicePrincipals/" + AGENT_ID + "/microsoft.graph.agentIdentity/sponsors";

        RecordingGraphEndpoint endpoint = new RecordingGraphEndpoint(path -> {
            if (AgentIdentityProcessing.AGENT_IDENTITIES.equals(path)) {
                return new JSONArray().put(agent(twenty));
            }
            return sponsorsPath.equals(path) ? all : null;
        });

        ConnectorObject agent = search(endpoint, null, new OperationOptionsBuilder().build()).get(0);

        assertEquals(sponsorsPath, endpoint.requests.get(1)[0]);
        assertEquals(21, values(agent, "sponsors").size());
    }

    @Test
    public void testMissingPermissionNamesIt() {
        RecordingGraphEndpoint endpoint = new RecordingGraphEndpoint(path -> {
            throw new PermissionDeniedException("HTTP error 403 Forbidden (provider code: Authorization_RequestDenied)");
        });

        try {
            search(endpoint, null, new OperationOptionsBuilder().build());
            fail("Expected PermissionDeniedException");
        } catch (PermissionDeniedException e) {
            assertTrue(e.getMessage(), e.getMessage().contains("AgentIdentity.Read.All"));
            assertTrue(e.getMessage(), e.getMessage().contains("HTTP error 403"));
        }
    }

    @Test(expectedExceptions = UnsupportedOperationException.class)
    public void testUpdateIsRejected() {
        new MSGraphConnector().updateDelta(AgentIdentityProcessing.OBJECT_CLASS, new Uid(AGENT_ID),
                Collections.singleton(AttributeDeltaBuilder.build("accountEnabled", Collections.singletonList(false))),
                new OperationOptionsBuilder().build());
    }
}
