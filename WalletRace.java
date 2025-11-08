import java.util.ArrayList;
import java.util.List;
import java.util.Random;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicLong;

public class WalletRace {

    // cents for exact math (avoid double)
    static final long INITIAL_BALANCE = 20_00; // ₹20.00 (or $20.00), in cents
    static final long WITHDRAW_AMOUNT = 1_00;  // ₹1.00 per attempt
    static final int ATTEMPTS = 50;            // 50 concurrent withdrawal attempts
    static final int THREADS = 50;

    public static void main(String[] args) throws Exception {
        if (args.length == 0) {
            System.out.println("Usage: java WalletRace <buggy | fixed-sync | fixed-atomic>");
            return;
        }
        String mode = args[0].trim().toLowerCase();

        switch (mode) {
            case "buggy":
                runBuggy();
                break;
            case "fixed-sync":
                runFixedSync();
                break;
            case "fixed-atomic":
                runFixedAtomic();
                break;
            default:
                System.out.println("Unknown mode: " + mode);
                System.out.println("Usage: java WalletRace <buggy | fixed-sync | fixed-atomic>");
        }
    }

    // -----------------------------
    // 1) BUGGY VERSION (race prone)
    // -----------------------------
    static void runBuggy() throws Exception {
        System.out.println("=== BUGGY run (non-atomic check-then-update) ===");
        BuggyWallet wallet = new BuggyWallet(INITIAL_BALANCE);
        SimulationResult result = simulateWithdrawals(ATTEMPTS, WITHDRAW_AMOUNT, wallet::withdrawBuggy);
        printReport(result, wallet.getBalance(), "BUGGY");
    }

    static class BuggyWallet {
        private long balance; // NOT volatile; no locking

        BuggyWallet(long initial) {
            this.balance = initial;
        }

        long getBalance() { return balance; }

        // The classic race: read -> (sleep) -> write without synchronization.
        boolean withdrawBuggy(long amount) {
            if (balance >= amount) {
                // Simulate realistic delay between read and write
                randomShortWork();
                balance = balance - amount; // non-atomic write
                return true;
            } else {
                return false;
            }
        }
    }

    // ---------------------------------
    // 2) FIXED VERSION (synchronized)
    // ---------------------------------
    static void runFixedSync() throws Exception {
        System.out.println("=== FIXED-SYNC run (synchronized critical section) ===");
        SyncWallet wallet = new SyncWallet(INITIAL_BALANCE);
        SimulationResult result = simulateWithdrawals(ATTEMPTS, WITHDRAW_AMOUNT, wallet::withdrawSync);
        printReport(result, wallet.getBalance(), "FIXED-SYNC");
    }

    static class SyncWallet {
        private long balance;

        SyncWallet(long initial) {
            this.balance = initial;
        }

        long getBalance() { 
            synchronized (this) { return balance; } 
        }

        boolean withdrawSync(long amount) {
            synchronized (this) {
                if (balance >= amount) {
                    // even with delay, the lock protects balance
                    randomShortWork();
                    balance -= amount;
                    return true;
                } else {
                    return false;
                }
            }
        }
    }

    // ------------------------------------
    // 3) FIXED VERSION (Atomic + CAS loop)
    // ------------------------------------
    static void runFixedAtomic() throws Exception {
        System.out.println("=== FIXED-ATOMIC run (CAS loop) ===");
        AtomicWallet wallet = new AtomicWallet(INITIAL_BALANCE);
        SimulationResult result = simulateWithdrawals(ATTEMPTS, WITHDRAW_AMOUNT, wallet::withdrawAtomic);
        printReport(result, wallet.getBalance(), "FIXED-ATOMIC");
    }

    static class AtomicWallet {
        private final AtomicLong balance;

        AtomicWallet(long initial) {
            this.balance = new AtomicLong(initial);
        }

        long getBalance() { return balance.get(); }

        // Lock-free: read, check, CAS; retry if another thread changed it
        boolean withdrawAtomic(long amount) {
            while (true) {
                long current = balance.get();
                if (current < amount) return false;

                long next = current - amount;
                // optional delay to amplify contention
                randomShortWork();
                if (balance.compareAndSet(current, next)) {
                    return true; // success
                }
                // CAS failed → retry (another thread changed the balance)
            }
        }
    }

    // -----------------------------
    // Simulation + Reporting Utils
    // -----------------------------
    interface WithdrawFn {
        boolean apply(long amount);
    }

    static class SimulationResult {
        int successCount;
        int failureCount;
        long expectedFinal; // INITIAL_BALANCE - successCount * amount
        List<String> samples = new ArrayList<>();
    }

    static SimulationResult simulateWithdrawals(int attempts, long amount, WithdrawFn fn) throws Exception {
        ExecutorService pool = Executors.newFixedThreadPool(THREADS);
        CountDownLatch ready = new CountDownLatch(attempts);
        CountDownLatch fire = new CountDownLatch(1);
        CountDownLatch done = new CountDownLatch(attempts);

        final int[] success = {0};
        final int[] failure = {0};

        for (int i = 0; i < attempts; i++) {
            final int id = i;
            pool.submit(() -> {
                ready.countDown();
                try { fire.await(); } catch (InterruptedException ignored) {}
                boolean ok = fn.apply(amount);
                synchronized (success) {
                    if (ok) success[0]++; else failure[0]++;
                }
                done.countDown();
            });
        }

        // ensure all threads are ready, then fire together (maximize race)
        ready.await();
        fire.countDown();
        done.await();
        pool.shutdown();

        SimulationResult res = new SimulationResult();
        res.successCount = success[0];
        res.failureCount = failure[0];
        res.expectedFinal = INITIAL_BALANCE - (long) success[0] * amount;
        return res;
    }

    static void printReport(SimulationResult res, long actualFinal, String label) {
        System.out.println("\n--- " + label + " REPORT ---");
        System.out.printf("Initial balance:   %s%n", money(INITIAL_BALANCE));
        System.out.printf("Withdraw attempts: %d x %s%n", ATTEMPTS, money(WITHDRAW_AMOUNT));
        System.out.printf("Success count:     %d%n", res.successCount);
        System.out.printf("Failure count:     %d%n", res.failureCount);
        System.out.printf("Expected final:    %s (Initial - success * amount)%n", money(res.expectedFinal));
        System.out.printf("Actual final:      %s%n", money(actualFinal));
        if (!label.startsWith("FIXED") && actualFinal != res.expectedFinal) {
            System.out.println("‼️  MISMATCH detected → Race condition / lost update proved.");
        } else {
            System.out.println("✅  No mismatch → Balance integrity preserved.");
        }
    }

    // small random delay to amplify timing windows
    static final Random R = new Random();
    static void randomShortWork() {
        try {
            Thread.sleep(R.nextInt(3)); // 0–2 ms
        } catch (InterruptedException ignored) {}
    }

    static String money(long cents) {
        return "₹" + (cents / 100) + "." + String.format("%02d", cents % 100);
    }
}
