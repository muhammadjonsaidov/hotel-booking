import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.util.concurrent.CompletableFuture;

/**
 * Sends two concurrent POST /reservations for the same room and nights; prints both answers and the confirmed count.
 * Usage: java tools/RaceHttp.java [second-instance-url]; start the app with HOTEL_SLOW_STEP=1 to widen the gap.
 * The second request starts 500 ms later so both land in the check-to-save gap in a fixed order; the head start
 * also covers the first request warming up the insert path, which the GET /stats warm-up cannot reach.
 */
public class RaceHttp {
    static final String MAYA = """
            {"guestName":"Maya","guestEmail":"maya@example.com","room":"R7","checkIn":"2026-11-12","checkOut":"2026-11-14"}""";
    static final String OMAR = """
            {"guestName":"Omar","guestEmail":"omar@example.com","room":"R7","checkIn":"2026-11-12","checkOut":"2026-11-14"}""";

    public static void main(String[] args) throws Exception {
        String mayaBase = "http://localhost:5080";
        String omarBase = args.length > 0 ? args[0] : mayaBase;
        HttpClient client = HttpClient.newHttpClient();

        /* Warm-up: absorbs first-request start-up cost so it does not reorder the race. */
        client.send(HttpRequest.newBuilder(URI.create(mayaBase + "/stats")).build(),
                HttpResponse.BodyHandlers.ofString());

        System.out.println("Two bookings for R7, 2026-11-12 to 2026-11-14, sent at the same moment.");
        if (!omarBase.equals(mayaBase)) System.out.println("Maya -> " + mayaBase + "   Omar -> " + omarBase);
        System.out.println();

        /* Start both before awaiting either, so they run concurrently. */
        CompletableFuture<String> maya = book(client, mayaBase, MAYA);
        Thread.sleep(500); /* head start for the first request (see header) */
        CompletableFuture<String> omar = book(client, omarBase, OMAR);

        String mayaAnswer = maya.join();
        String omarAnswer = omar.join();
        System.out.println("Maya -> " + mayaAnswer);
        System.out.println("Omar -> " + omarAnswer);
        System.out.println();

        long accepted = java.util.stream.Stream.of(mayaAnswer, omarAnswer).filter(a -> a.startsWith("201")).count();
        System.out.println("Confirmed reservations for R7 on 12-14 Nov: " + accepted);
        System.out.println(accepted > 1
                ? "DOUBLE BOOKED: the room has two confirmed reservations for the same nights."
                : "CORRECT: one booking was accepted and one was refused.");
    }

    static CompletableFuture<String> book(HttpClient client, String base, String body) {
        HttpRequest request = HttpRequest.newBuilder(URI.create(base + "/reservations"))
                .header("Content-Type", "application/json")
                .POST(HttpRequest.BodyPublishers.ofString(body))
                .build();
        return client.sendAsync(request, HttpResponse.BodyHandlers.ofString())
                .thenApply(response -> reason(response.statusCode()) + response.body());
    }

    static String reason(int status) {
        return switch (status) {
            case 201 -> "201 Created   ";
            case 409 -> "409 Conflict  ";
            case 400 -> "400 Bad Request  ";
            default -> status + "  ";
        };
    }
}
