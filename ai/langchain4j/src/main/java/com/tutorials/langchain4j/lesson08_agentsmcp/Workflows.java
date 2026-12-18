package com.tutorials.langchain4j.lesson08_agentsmcp;

import java.util.Locale;
import java.util.Map;

import com.tutorials.langchain4j.lesson04_tools.ShopTools;

import dev.langchain4j.agentic.AgenticServices;
import dev.langchain4j.agentic.UntypedAgent;
import dev.langchain4j.agentic.scope.AgenticScope;
import dev.langchain4j.agentic.supervisor.SupervisorAgent;
import dev.langchain4j.agentic.supervisor.SupervisorResponseStrategy;
import dev.langchain4j.model.chat.ChatModel;

/**
 * Lesson 08: two workflow shapes from {@code langchain4j-agentic}.
 *
 * <ul>
 *   <li>Sequential: a fixed pipeline. Each agent reads its inputs from the shared scope and writes
 *       its output key. Code decides the order, so it is predictable and cheap.</li>
 *   <li>Supervisor: a planner model picks the next agent at every step from the agents'
 *       descriptions, until it answers "done" or hits {@code maxAgentsInvocations}.</li>
 * </ul>
 *
 * Non-AI agents (plain Java functions over the scope) sit next to AI agents in both shapes.
 *
 * <p>Author: Animesh Kumar Dubey
 */
public final class Workflows {

    /** Catalog prices, as in the lesson 06 knowledge base. */
    static final Map<String, String> PRICES = Map.of(
            "Aero Helmet", "89.90 EUR",
            "Commuter Helmet", "59.00 EUR",
            "Beam 800", "49.00 EUR");

    private Workflows() {
    }

    /** priceLookup (Java) then blurbWriter (AI) then blurbEditor (AI). Input key: "product". */
    public static UntypedAgent blurbPipeline(ChatModel model) {
        var priceLookup = AgenticServices.nonAiAgentBuilder(
                        (AgenticScope scope) -> PRICES.getOrDefault((String) scope.readState("product"), "unknown"))
                .name("priceLookup")
                .description("Looks up the catalog price of a product")
                .inputKey(String.class, "product")
                .outputKey("price")
                .build();
        ShopAgents.BlurbWriter writer = AgenticServices.agentBuilder(ShopAgents.BlurbWriter.class)
                .chatModel(model)
                .build();
        ShopAgents.BlurbEditor editor = AgenticServices.agentBuilder(ShopAgents.BlurbEditor.class)
                .chatModel(model)
                .build();
        return AgenticServices.sequenceBuilder()
                .subAgents(priceLookup, writer, editor)
                .outputKey("finalBlurb")
                .build();
    }

    /**
     * A supervisor over two Java agents and one AI agent. {@code LAST} returns the output of the
     * last agent that ran (the reply); {@code SUMMARY} would return the planner's own recap.
     */
    public static SupervisorAgent supportSupervisor(ChatModel plannerModel, ChatModel agentModel,
            int maxAgentsInvocations) {
        var orderLookup = AgenticServices.nonAiAgentBuilder((AgenticScope scope) -> {
                    ShopTools.Order order = ShopTools.ORDERS.get(String.valueOf(scope.readState("orderId")));
                    return order == null
                            ? "No such order."
                            : String.format(Locale.ROOT, "Order %s is %s, total %.2f %s.",
                                    order.id(), order.status(), order.total(), order.currency());
                })
                .name("orderLookup")
                .description("Looks up the status and total of an order by its id")
                .inputKey(String.class, "orderId")
                .outputKey("orderFacts")
                .build();
        var converter = AgenticServices.nonAiAgentBuilder((AgenticScope scope) -> {
                    double amount = Double.parseDouble(String.valueOf(scope.readState("amount")));
                    String to = String.valueOf(scope.readState("to"));
                    double converted = new ShopTools().convert(amount, String.valueOf(scope.readState("from")), to);
                    return String.format(Locale.ROOT, "That is %.2f %s.", converted, to);
                })
                .name("currencyConverter")
                .description("Converts an amount of money from one currency to another")
                .inputKeys(String.class, "amount", String.class, "from", String.class, "to")
                .outputKey("converted")
                .build();
        ShopAgents.ReplyWriter replyWriter = AgenticServices.agentBuilder(ShopAgents.ReplyWriter.class)
                .chatModel(agentModel)
                .build();
        return AgenticServices.supervisorBuilder()
                .chatModel(plannerModel)
                .subAgents(orderLookup, converter, replyWriter)
                .responseStrategy(SupervisorResponseStrategy.LAST)
                .maxAgentsInvocations(maxAgentsInvocations)
                .build();
    }
}
