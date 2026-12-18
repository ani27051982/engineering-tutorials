package com.tutorials.langchain4j.lesson02_aiservices;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;

import com.tutorials.langchain4j.fakes.FakeChatModel;
import com.tutorials.langchain4j.fakes.Requests;

import dev.langchain4j.model.chat.response.ChatResponse;
import dev.langchain4j.service.Result;

/**
 * Lesson 02 entry point.
 *
 * <p>Author: Animesh Kumar Dubey
 */
public final class AiServicesDemo {

    private AiServicesDemo() {
    }

    public static void main(String[] args) throws Exception {
        FakeChatModel model = AiServicesBasics.model();
        ShopAssistant assistant = AiServicesBasics.shopAssistant(model);

        System.out.println("== 02-ai-services ==");
        System.out.println("plain service:   " + AiServicesBasics.plainAssistant(model).chat("hello"));
        System.out.println("system template: " + assistant.answer("Spoke & Chain", "When are you open?"));
        System.out.println("  system sent:   " + Requests.systemText(model.lastRequest()).strip().replace("\n", " | "));
        System.out.println("translate:       " + assistant.translate("good morning", "French"));
        System.out.println("  user sent:     " + Requests.lastUserText(model.lastRequest()));
        System.out.println("summarize {{it}}:" + " " + assistant.summarize("The rear derailleur needs a new cable and fresh grease"));
        System.out.println("-parameters:     " + assistant.reverse("chain"));

        Result<String> result = assistant.answerWithMetadata("Do you repair e-bikes?");
        System.out.println("Result<String>:  " + result.content() + " [finish=" + result.finishReason()
                + ", tokens=" + result.tokenUsage().totalTokenCount() + "]");

        List<String> partials = new ArrayList<>();
        CompletableFuture<ChatResponse> done = new CompletableFuture<>();
        assistant.stream("When are you open?")
                .onPartialResponse(partials::add)
                .onCompleteResponse(done::complete)
                .onError(done::completeExceptionally)
                .start();
        System.out.println("TokenStream:     " + partials.size() + " partials -> "
                + done.get(5, TimeUnit.SECONDS).aiMessage().text());
    }
}
