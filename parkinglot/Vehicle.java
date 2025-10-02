import java.time.LocalDateTime;
import java.util.*;
import java.util.concurrent.*;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.stream.Collectors;

// --- Enums ---
enum VehicleType { MOTORCYCLE, CAR, BUS }
enum SlotType   { MOTORCYCLE, CAR, BUS }

// --- Vehicle ---
abstract class Vehicle {
    private final String licensePlate;
    private final VehicleType type;
    public Vehicle(String licensePlate, VehicleType type) {
        this.licensePlate = licensePlate; this.type = type;
    }
    public String getLicensePlate() { return licensePlate; }
    public VehicleType getType() { return type; }
}
class Motorcycle extends Vehicle { public Motorcycle(String lp){ super(lp, VehicleType.MOTORCYCLE); } }
class Car extends Vehicle { public Car(String lp){ super(lp, VehicleType.CAR); } }
class Bus extends Vehicle { public Bus(String lp){ super(lp, VehicleType.BUS); } }

// --- ParkingSlot ---
class ParkingSlot {
    private final String id;
    private final SlotType slotType;
    private final int level;
    private final AtomicBoolean occupied = new AtomicBoolean(false);
    private volatile Vehicle currentVehicle;

    public ParkingSlot(String id, SlotType slotType, int level) {
        this.id = id; this.slotType = slotType; this.level = level;
    }
    public String getId() { return id; }
    public SlotType getSlotType() { return slotType; }
    public int getLevel() { return level; }
    // Try to occupy; returns true only if it was free and we set it.
    public boolean occupy(Vehicle v) {
        if (occupied.compareAndSet(false, true)) {
            currentVehicle = v;
            return true;
        }
        return false;
    }
    // Free the slot
    public void free() {
        currentVehicle = null;
        occupied.set(false);
    }
    public boolean isOccupied() { return occupied.get(); }
    public Optional<Vehicle> getCurrentVehicle() { return Optional.ofNullable(currentVehicle); }
    @Override public String toString() {
        return String.format("Slot[%s|%s|L%d|occupied=%s]", id, slotType, level, occupied.get());
    }
}

// --- ParkingTicket ---
class ParkingTicket {
    private final String ticketId;
    private final String licensePlate;
    private final String slotId;
    private final int level;
    private final LocalDateTime inTime;
    public ParkingTicket(String ticketId, String licensePlate, String slotId, int level, LocalDateTime inTime) {
        this.ticketId = ticketId; this.licensePlate = licensePlate; this.slotId = slotId; this.level = level; this.inTime = inTime;
    }
    public String getTicketId() { return ticketId; }
    public String getSlotId() { return slotId; }
    public int getLevel() { return level; }
    public String getLicensePlate() { return licensePlate; }
    public LocalDateTime getInTime() { return inTime; }
    @Override public String toString() {
        return "Ticket{" + ticketId + ", slot=" + slotId + ", level=" + level + ", in=" + inTime + "}";
    }
}

// --- Level ---
class Level {
    private final int levelNumber;
    // free slots per slottype
    private final Map<SlotType, ConcurrentLinkedQueue<ParkingSlot>> freeByType = new ConcurrentHashMap<>();
    private final Map<String, ParkingSlot> allSlotsById = new ConcurrentHashMap<>();

    public Level(int levelNumber) {
        this.levelNumber = levelNumber;
        for (SlotType s : SlotType.values()) freeByType.put(s, new ConcurrentLinkedQueue<>());
    }

    public void addSlot(ParkingSlot slot) {
        allSlotsById.put(slot.getId(), slot);
        freeByType.get(slot.getSlotType()).offer(slot);
    }

    // Acceptable slot type ordering for a given vehicle (configurable here)
    private List<SlotType> acceptableSlotTypes(Vehicle v) {
        switch (v.getType()) {
            case MOTORCYCLE: return Arrays.asList(SlotType.MOTORCYCLE, SlotType.CAR, SlotType.BUS);
            case CAR:        return Arrays.asList(SlotType.CAR, SlotType.BUS);
            case BUS:        return Arrays.asList(SlotType.BUS);
            default: return Collections.emptyList();
        }
    }

    // Try to find and occupy a slot on this level for vehicle v.
    public ParkingSlot findAndOccupySlot(Vehicle v) {
        for (SlotType desired : acceptableSlotTypes(v)) {
            ConcurrentLinkedQueue<ParkingSlot> q = freeByType.get(desired);
            ParkingSlot slot;
            while ((slot = q.poll()) != null) { // poll removes atomically
                boolean ok = slot.occupy(v);
                if (ok) {
                    // occupied successfully
                    return slot;
                }
                // else: somebody else occupied it (rare) -> try next polled slot
            }
        }
        return null; // none on this level
    }

    // Free the slot and put back to queue
    public boolean freeSlot(String slotId) {
        ParkingSlot slot = allSlotsById.get(slotId);
        if (slot == null) return false;
        slot.free();
        freeByType.get(slot.getSlotType()).offer(slot);
        return true;
    }

    public Optional<ParkingSlot> getSlotById(String slotId) {
        return Optional.ofNullable(allSlotsById.get(slotId));
    }

    public int getLevelNumber() { return levelNumber; }

    public String statusSummary() {
        StringBuilder sb = new StringBuilder("Level " + levelNumber + " status:\n");
        for (SlotType s : SlotType.values()) {
            long free = freeByType.get(s).size();
            long total = allSlotsById.values().stream().filter(p -> p.getSlotType() == s).count();
            sb.append(String.format("  %s: free=%d total=%d\n", s, free, total));
        }
        return sb.toString();
    }
}

// --- ParkingLot ---
class ParkingLot {
    private final List<Level> levels = new ArrayList<>();
    private final ConcurrentMap<String, ParkingTicket> activeTickets = new ConcurrentHashMap<>();

    public ParkingLot(int numberOfLevels) {
        for (int i = 0; i < numberOfLevels; i++) levels.add(new Level(i));
    }

    public void addSlotToLevel(int levelNumber, ParkingSlot slot) {
        if (levelNumber < 0 || levelNumber >= levels.size()) throw new IllegalArgumentException("invalid level");
        levels.get(levelNumber).addSlot(slot);
    }

    // park - returns ticket or null if full
    public ParkingTicket parkVehicle(Vehicle v) {
        for (Level level : levels) {
            ParkingSlot slot = level.findAndOccupySlot(v);
            if (slot != null) {
                String ticketId = UUID.randomUUID().toString();
                ParkingTicket t = new ParkingTicket(ticketId, v.getLicensePlate(), slot.getId(), level.getLevelNumber(), LocalDateTime.now());
                activeTickets.put(ticketId, t);
                return t;
            }
        }
        return null; // no slot found across all levels
    }

    // unpark - returns ticket if ok, else null
    public ParkingTicket unpark(String ticketId) {
        ParkingTicket t = activeTickets.remove(ticketId);
        if (t == null) return null;
        // find level and free slot
        Level level = levels.get(t.getLevel());
        boolean ok = level.freeSlot(t.getSlotId());
        if (!ok) {
            // inconsistent state — ideally log/alert
        }
        return t;
    }

    public String status() {
        return levels.stream().map(Level::statusSummary).collect(Collectors.joining("\n"));
    }
}

// --- Demo main ---
class Demo {
    public static void main(String[] args) {
        ParkingLot lot = new ParkingLot(2); // 2 levels

        // add some slots
        lot.addSlotToLevel(0, new ParkingSlot("L0-S1", SlotType.MOTORCYCLE, 0));
        lot.addSlotToLevel(0, new ParkingSlot("L0-S2", SlotType.CAR, 0));
        lot.addSlotToLevel(0, new ParkingSlot("L0-S3", SlotType.CAR, 0));
        lot.addSlotToLevel(1, new ParkingSlot("L1-S1", SlotType.BUS, 1));
        lot.addSlotToLevel(1, new ParkingSlot("L1-S2", SlotType.CAR, 1));

        System.out.println(lot.status());

        ParkingTicket t1 = lot.parkVehicle(new Car("KA-01-0001"));
        System.out.println("Parked: " + t1);

        ParkingTicket t2 = lot.parkVehicle(new Motorcycle("KA-02-1234"));
        System.out.println("Parked: " + t2);

        ParkingTicket t3 = lot.parkVehicle(new Bus("KA-03-9999"));
        System.out.println("Parked: " + t3);

        System.out.println("Status after parking:\n" + lot.status());

        // unpark t1
        ParkingTicket freed = lot.unpark(t1.getTicketId());
        System.out.println("Unparked: " + freed);

        System.out.println("Status final:\n" + lot.status());
    }
}
