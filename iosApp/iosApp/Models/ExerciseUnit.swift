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
        // Unit 1: showcase of the exercises with prebaked animation icons.
        ExerciseUnit(id: 1, name: "Warm Up", exercises: ["FloatBall", "Windmill", "Candle", "Dandelion"], completions: 0, isUnlocked: true),
        // Units 2-8: progression mixing breathing patterns with animated exercises.
        ExerciseUnit(id: 2, name: "Find Your Rhythm", exercises: ["MIE", "4-0-4", "FloatBall"], completions: 0, isUnlocked: false),
        ExerciseUnit(id: 3, name: "Deep Focus", exercises: ["4-1-5", "Candle", "Windmill"], completions: 0, isUnlocked: false),
        ExerciseUnit(id: 4, name: "Steady Flow", exercises: ["4-2-5", "Windmill", "Dandelion"], completions: 0, isUnlocked: false),
        ExerciseUnit(id: 5, name: "Calm & Center", exercises: ["4-2-5", "Candle"], completions: 0, isUnlocked: false),
        ExerciseUnit(id: 6, name: "Endurance", exercises: ["4-7-11", "Windmill"], completions: 0, isUnlocked: false),
        ExerciseUnit(id: 7, name: "Inner Balance", exercises: ["4-3-5", "Windmill", "Candle"], completions: 0, isUnlocked: false),
        ExerciseUnit(id: 8, name: "Mastery", exercises: ["4-7-11", "Windmill", "Dandelion"], completions: 0, isUnlocked: false),
    ]
}
