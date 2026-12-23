package example;

public class Worker {
    public static void main(String[] args) throws Exception {
        Thread.sleep(Long.parseLong(System.getenv().getOrDefault("START_DELAY_MS", "0")));
        Common.serve("worker");
    }
}
