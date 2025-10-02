import java.lang.String;

public class Vehicle {
    private VehicleType type;
    private String registrationNumber;

    Vehicle(VehicleType type, String registrationNumber) {
        this.type = type;
        this.registrationNumber = registrationNumber;
    }
}