import Foundation

struct ExerciseUnit: Identifiable {
    let id: Int
    let name: String
    let exercises: [String]
    var completions: Int
    var isUnlocked: Bool

    var medal: String? {
        switch completions {
        case 5...: return "🥇"
        case 4: return "🥈"
        case 3: return "🥉"
        default: return nil
        }
    }

    static let allUnits: [ExerciseUnit] = [
        // Unit 1: exercises with prebaked animation icons.
        ExerciseUnit(id: 1, name: "Unit 1", exercises: ["FloatBall", "Windmill", "Candle", "Dandelion"], completions: 0, isUnlocked: true),
        // Unit 2: breathing-pattern exercises (no bespoke icon yet).
        ExerciseUnit(id: 2, name: "Unit 2", exercises: ["MIE", "4-0-4", "4-1-5", "4-2-5", "4-3-5", "4-7-11"], completions: 0, isUnlocked: false),
    ]
}
