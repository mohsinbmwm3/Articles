# Articles

▶️ How to run WalletRace.Java
# Compile
javac WalletRace.java

# 1) Show the bug
java WalletRace buggy

# 2) Show a simple fix (synchronized)
java WalletRace fixed-sync

# 3) Show a lock-free fix (AtomicLong + CAS)
java WalletRace fixed-atomic
