const FORMATS = {
    date: { dateStyle: "medium" },
    time: { timeStyle: "short" },
    datetime: { dateStyle: "medium", timeStyle: "short" },
}

export function localTime() {
    return {
        init() {
            const at = new Date(this.$el.dateTime)
            if (Number.isNaN(at.getTime())) return
            const format =
                FORMATS[this.$el.dataset.appTimeStyle] ?? FORMATS.datetime
            this.$el.textContent = new Intl.DateTimeFormat(
                undefined,
                format,
            ).format(at)
        },
    }
}
