export async function readVersionAnswer(request) {
    try {
        const { data } = await request
        return { latest: data, isConflict: false }
    } catch (error) {
        const newer = error.response?.data?.state
        if (!newer) {
            throw error
        }
        return { latest: newer, isConflict: true, error }
    }
}
