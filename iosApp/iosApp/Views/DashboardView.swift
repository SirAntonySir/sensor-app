import SwiftUI
import shared

struct DashboardView: View {
    @ObservedObject var viewModel: SensorViewModel

    var body: some View {
        ScrollView {
            VStack(spacing: 16) {
                headerSection
                unitsSection
            }
            .padding()
        }
        .navigationTitle("Sensor App")
        .background(Color(.systemGroupedBackground))
        .toolbar {
            ToolbarItem(placement: .topBarTrailing) {
                NavigationLink {
                    SettingsView()
                } label: {
                    Image(systemName: "gearshape")
                }
            }
        }
    }

    private var headerSection: some View {
        VStack(spacing: 8) {
            // Live spinning windmill, scaled up with its bottom faded into the
            // background so it reads as part of the screen.
            WindmillHeroView()
                .frame(maxWidth: .infinity)
                .frame(height: 190)

            Text("Breathing Exercises")
                .font(.title2.bold())

            Text("Complete exercises to earn medals and unlock new units")
                .font(.subheadline)
                .foregroundStyle(.secondary)
                .multilineTextAlignment(.center)
        }
        .padding(.vertical, 24)
    }

    private var unitsSection: some View {
        VStack(spacing: 12) {
            ForEach(viewModel.units) { unit in
                NavigationLink {
                    UnitDetailView(unit: unit, viewModel: viewModel)
                } label: {
                    UnitCard(unit: unit)
                }
            }
        }
    }
}

struct UnitCard: View {
    let unit: ExerciseUnit

    var body: some View {
        HStack(spacing: 20) {
            // Big unit number instead of a badge/box.
            Text("\(unit.id)")
                .font(.system(size: 40, weight: .semibold, design: .rounded))
                .foregroundStyle(unit.isUnlocked ? Color.teal : Color.secondary)
                .frame(minWidth: 40)

            VStack(alignment: .leading, spacing: 4) {
                HStack(spacing: 8) {
                    Text(unit.name)
                        .font(.headline)
                        .foregroundStyle(unit.isUnlocked ? .primary : .secondary)
                    if let medal = unit.medal {
                        Text(medal)
                    }
                }

                Text(unit.exercises.joined(separator: ", "))
                    .font(.caption)
                    .foregroundStyle(.secondary)
            }

            Spacer()

            Image(systemName: unit.isUnlocked ? "chevron.right" : "lock.fill")
                .foregroundStyle(.secondary)
        }
        .padding()
        .background(Color(.secondarySystemGroupedBackground))
        .clipShape(RoundedRectangle(cornerRadius: 16))
        .opacity(unit.isUnlocked ? 1 : 0.6)
    }
}

// MARK: - Windmill Hero Bridge

struct WindmillHeroView: UIViewControllerRepresentable {
    func makeUIViewController(context: Context) -> UIViewController {
        ComposeViewControllersKt.WindmillHeroViewController()
    }

    func updateUIViewController(_ uiViewController: UIViewController, context: Context) {}
}

#Preview {
    NavigationStack {
        DashboardView(viewModel: SensorViewModel())
    }
}
