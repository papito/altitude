package altitude.core.models

import play.twirl.api.HtmlFormat

import scala.util.Try

/** Where a shortcut is live. A screen inside another shares its keys: one of Asset detail is live in the Edit panel too. */
enum ShortcutScreen(val label: String):
  case Everywhere extends ShortcutScreen("Everywhere")
  case ResultsGrid extends ShortcutScreen("Results grid")
  case AssetDetail extends ShortcutScreen("Asset detail")
  case EditPanel extends ShortcutScreen("Edit panel")
  case CropTool extends ShortcutScreen("Crop tool")
  case Curation extends ShortcutScreen("Curation")

  private def within: Option[ShortcutScreen] = this match
    case EditPanel => Some(AssetDetail)
    case CropTool => Some(EditPanel)
    case _ => None

  /** This screen and those it is inside */
  private def chain: List[ShortcutScreen] = this :: within.toList.flatMap(_.chain)

  /** Whether the shortcuts of the two screens are live at once */
  def overlaps(other: ShortcutScreen): Boolean =
    this == Everywhere || other == Everywhere || chain.contains(other) || other.chain.contains(this)

/** A row of the list of shortcuts. `what` says what it does, each key in it in backticks. */
sealed trait ShortcutRow:
  def screen: ShortcutScreen
  def what: String

  /** The label of its row: `what` up to its first full stop */
  def label: String = what.split("\\. ", 2).head

/**
 * A shortcut an account can change. `keys` are its default, in the form [[Shortcuts.isValid]] takes. `alias` works beside the
 * default alone: once the shortcut is changed, the alias is gone too.
 */
final case class Shortcut(
    id: String,
    screen: ShortcutScreen,
    what: String,
    keys: String,
    alias: Option[String] = None,
    suffix: String = "")
  extends ShortcutRow

/** A shortcut no one can change: `keysText` is how the list writes it. `holds` are the keys it takes on its screen. */
final case class FixedShortcut(screen: ShortcutScreen, keysText: String, what: String, holds: Set[String] = Set.empty)
  extends ShortcutRow

/**
 * The registry of keyboard shortcuts, the "By screen" list of User Preferences in its order, and the form of their keys: the
 * parts joined by a space, the modifiers first and in this order, `mod` (Ctrl or Cmd), `alt`, `shift`, then the key, as
 * `static/js/common/shortcut-keys.js` reads a press: "m", "mod shift z", "arrowleft", "space", "+".
 */
object Shortcuts:
  object Id:
    val SELECT_ALL = "select-all"
    val UNDO_CHANGE = "undo-change"
    val PREVIOUS_ASSET = "previous-asset"
    val NEXT_ASSET = "next-asset"
    val PLAY = "play"
    val DETAIL_PANEL = "detail-panel"
    val FACE_HIGHLIGHTS = "face-highlights"
    val FULLSCREEN = "fullscreen"
    val SHOW_ORIGINAL = "show-original"
    val EDIT_PANEL = "edit-panel"
    val CROP_TOOL = "crop-tool"
    val UNDO = "undo"
    val REDO = "redo"
    val CROP_GUIDE = "crop-guide"
    val CROP_ORIENTATION = "crop-orientation"
    val KEEP_LEFT = "keep-left"
    val KEEP_RIGHT = "keep-right"
    val RECYCLE_LEFT = "recycle-left"
    val RECYCLE_RIGHT = "recycle-right"
    val PIN = "pin"
    val RESOLVE = "resolve"
    val KEEP_ALL = "keep-all"
    val STACK_SET = "stack-set"
    val RECYCLE_BUNDLE = "recycle-bundle"
    val HISTOGRAM = "histogram"
    val LOUPE = "loupe"
    val LOUPE_UP = "loupe-up"
    val LOUPE_DOWN = "loupe-down"
    val CURATION_UNDO = "curation-undo"
    val NEXT_SEQUENCE = "next-sequence"
    val PREVIOUS_SEQUENCE = "previous-sequence"
    val SEQUENCE_RAIL = "sequence-rail"

  import ShortcutScreen.*

  val rows: List[ShortcutRow] = List(
    FixedShortcut(Everywhere, "`Esc`", "Dismisses the active menu, dialog, or panel"),
    Shortcut(Id.SELECT_ALL, ResultsGrid, "Select all. Press again to include excluded assets.", "mod a"),
    Shortcut(Id.UNDO_CHANGE, ResultsGrid, "Undoes the last change while its message shows", "mod z"),
    FixedShortcut(
      ResultsGrid,
      "`Shift`+click",
      "Toggles asset selection. After Select all, adds back an excluded asset or exits Select all with the other loaded assets selected."
    ),
    FixedShortcut(
      ResultsGrid,
      "`Shift`+`Ctrl/Cmd`+click",
      "Includes or excludes an asset after Select all. Otherwise, `Shift`+click."),
    FixedShortcut(
      ResultsGrid,
      "`Shift`+drag",
      "Selects assets inside the box. After Select all, adds back excluded assets in the box."),
    FixedShortcut(
      ResultsGrid,
      "`Shift`+`Ctrl/Cmd`+drag",
      "Excludes boxed assets from Select all. Otherwise, works like `Shift`+drag."),
    FixedShortcut(ResultsGrid, "`Esc`", "Cancels box selection"),
    Shortcut(Id.PREVIOUS_ASSET, AssetDetail, "Previous asset", "arrowleft"),
    Shortcut(Id.NEXT_ASSET, AssetDetail, "Next asset", "arrowright"),
    Shortcut(Id.PLAY, AssetDetail, "Plays or pauses a video", "space"),
    Shortcut(Id.DETAIL_PANEL, AssetDetail, "Opens or closes the Detail panel", "m"),
    Shortcut(Id.FACE_HIGHLIGHTS, AssetDetail, "Shows or hides the Face highlights", "p"),
    Shortcut(Id.FULLSCREEN, AssetDetail, "Enters or leaves fullscreen", "f"),
    Shortcut(Id.SHOW_ORIGINAL, AssetDetail, "Hold to show the original", "\\", suffix = " (hold)"),
    Shortcut(Id.EDIT_PANEL, AssetDetail, "Toggles the Edit panel. Requires Edit images.", "e"),
    FixedShortcut(
      AssetDetail,
      "`Esc`",
      "Exits fullscreen, clears the selected face, or closes Asset detail, one step per press."),
    Shortcut(Id.CROP_TOOL, EditPanel, "Opens or closes the Crop tool", "c"),
    Shortcut(Id.UNDO, EditPanel, "Undo", "mod z"),
    Shortcut(Id.REDO, EditPanel, "Redo", "mod shift z", alias = Some("mod y")),
    FixedShortcut(EditPanel, "`Enter`", "Saves edits when no button or link has focus", holds = Set("enter")),
    FixedShortcut(
      EditPanel,
      "`Esc`",
      "Turns off the Level tool, prompts about unsaved edits, or closes the Crop tool, one step per press."),
    Shortcut(Id.CROP_GUIDE, CropTool, "Next crop guide", "o"),
    Shortcut(Id.CROP_ORIENTATION, CropTool, "Switches crop orientation", "x"),
    FixedShortcut(CropTool, "`←` `→` `↑` `↓`", "Moves the crop by 1 pixel, or 10 with `Shift`"),
    FixedShortcut(
      Curation,
      "`←` `↑` / `→` `↓`",
      "Moves focus between frames",
      holds = Set("arrowleft", "arrowup", "arrowright", "arrowdown")),
    Shortcut(Id.KEEP_LEFT, Curation, "Toggles Keep for the left frame", "1"),
    Shortcut(Id.KEEP_RIGHT, Curation, "Toggles Keep for the right frame", "2"),
    Shortcut(Id.RECYCLE_LEFT, Curation, "Recycles the left frame", "shift 1"),
    Shortcut(Id.RECYCLE_RIGHT, Curation, "Recycles the right frame", "shift 2"),
    Shortcut(Id.PIN, Curation, "Pins the focused frame and moves to the next", "space"),
    Shortcut(Id.RESOLVE, Curation, "Keeps selected frames and recycles the rest", "enter"),
    Shortcut(Id.KEEP_ALL, Curation, "Keep all", "a"),
    Shortcut(Id.STACK_SET, Curation, "Stacks all frames under the focused one", "s"),
    Shortcut(Id.RECYCLE_BUNDLE, Curation, "Recycles the focused Bundle and preserves marked frames", "r"),
    Shortcut(Id.HISTOGRAM, Curation, "Shows or hides the Histogram", "h"),
    Shortcut(Id.LOUPE, Curation, "Shows or hides the Loupe", "l"),
    Shortcut(Id.LOUPE_UP, Curation, "Zooms the Loupe in", "+", alias = Some("=")),
    Shortcut(Id.LOUPE_DOWN, Curation, "Zooms the Loupe out", "-"),
    Shortcut(Id.CURATION_UNDO, Curation, "Undoes the last action", "z"),
    Shortcut(Id.NEXT_SEQUENCE, Curation, "Next open Sequence", "n"),
    Shortcut(Id.PREVIOUS_SEQUENCE, Curation, "Previous open Sequence", "p"),
    Shortcut(Id.SEQUENCE_RAIL, Curation, "Shows or hides the Sequence rail", "q"),
    FixedShortcut(Curation, "`↑` `↓` `Home` `End`", "Moves focus in the Sequence rail", holds = Set("home", "end")),
    FixedShortcut(Curation, "`Esc`", "Closes Curation")
  )

  val all: List[Shortcut] = rows.collect { case shortcut: Shortcut => shortcut }

  private val byId: Map[String, Shortcut] = all.map(shortcut => shortcut.id -> shortcut).toMap

  def get(id: String): Option[Shortcut] = byId.get(id)

  /** The shortcut a template or a guide figure's hint names. Throws on an unknown ID, which is a mistake in the code */
  def of(id: String): Shortcut = byId.getOrElse(id, throw IllegalArgumentException(s"No shortcut [$id]"))

  /** The screens in the order of the list */
  val screens: List[ShortcutScreen] = rows.map(_.screen).distinct

  private val MODIFIERS = List("mod", "alt", "shift")

  /** What a press can never be: Esc closes the editor and Tab moves on, and a modifier alone records nothing */
  private val REFUSED =
    Set("escape", "tab", "shift", "control", "meta", "alt", "altgraph", "capslock", "os", "fn", "dead", "process", "unidentified")

  private val NAMED_KEY = "[a-z][a-z0-9]{1,23}".r

  /** Whether `keys` are keys in the registry's form: modifiers in their order, each once, then one key */
  def isValid(keys: String): Boolean =
    val parts = keys.split(" ", -1).toList
    val key = parts.last
    val mods = parts.init
    mods == MODIFIERS.filter(mods.contains) && mods.distinct == mods && !REFUSED.contains(key) && !MODIFIERS.contains(key) &&
    (NAMED_KEY.matches(key) || (key.codePointCount(0, key.length) == 1 && !key.isBlank && key == key.toLowerCase))

  private val MODIFIER_LABELS = Map("mod" -> "Ctrl/Cmd", "alt" -> "Alt", "shift" -> "Shift")
  private val KEY_LABELS = Map(
    "arrowleft" -> "←",
    "arrowright" -> "→",
    "arrowup" -> "↑",
    "arrowdown" -> "↓",
    "space" -> "Space",
    "pageup" -> "Page Up",
    "pagedown" -> "Page Down")

  /** The keys as people read them, a label to a part. Keep in step with `labelsOf` in `static/js/common/shortcut-keys.js`. */
  def labelsOf(keys: String): List[String] =
    keys.split(" ").toList.map(part => MODIFIER_LABELS.get(part).orElse(KEY_LABELS.get(part)).getOrElse(part.capitalize))

  /** "Ctrl/Cmd+Shift+Z" */
  def text(keys: String): String = labelsOf(keys).mkString("+")

  /** The "+" that joins a key to the next key or gesture, apart so a stylesheet can space it */
  private val PLUS = """<span class="key-plus">+</span>"""

  /** Each key a `kbd`, joined by "+" */
  def html(keys: String): String = labelsOf(keys).map(label => s"<kbd>${HtmlFormat.escape(label).body}</kbd>").mkString(PLUS)

  /** A text with each key in backticks, as markup with each key a `kbd`, and a "+" beside a key marked as in [[html]] */
  def ticksHtml(text: String): String =
    val parts = text.split("`", -1)
    parts.zipWithIndex.map {
      case (part, i) =>
        val escaped = HtmlFormat.escape(part).body
        if i % 2 == 1 then s"<kbd>$escaped</kbd>"
        else
          val afterKey = if i > 0 && escaped.startsWith("+") then PLUS + escaped.drop(1) else escaped
          if i < parts.length - 1 && afterKey.endsWith("+") then afterKey.dropRight(1) + PLUS else afterKey
    }.mkString

  /** The plain text of [[ticksHtml]] */
  def ticksText(text: String): String = text.replace("`", "")

/** What came of a change of a shortcut: its new keys, or keys swapped with `other`. `message` says it in the snackbar's words. */
enum ShortcutChange(val message: String):
  case Changed(keys: String) extends ShortcutChange(s"Shortcut changed to ${Shortcuts.text(keys)}.")
  case Reset(keys: String) extends ShortcutChange(s"Shortcut reset to ${Shortcuts.text(keys)}.")
  case Swapped(other: Shortcut) extends ShortcutChange("Shortcuts swapped.")

/**
 * Keys pressed for a shortcut that another live shortcut, `holder`, stands in the way of: it has `held`, the keys themselves or
 * the alias that comes back with a default. `swap` tells whether the two may exchange keys; `html` and `text` say so in the
 * editor's words.
 */
final case class TakenKeys(keys: String, held: String, holder: ShortcutRow, swap: Boolean, now: String):
  private def taken(keysOut: String, labelOut: String): String =
    s"“$labelOut” already uses $keysOut in ${holder.screen.label}."

  def html: String =
    val start = taken(Shortcuts.html(held), Shortcuts.ticksHtml(holder.label))
    holder match
      case _: FixedShortcut => s"$start Fixed shortcut. Try different keys."
      case _ if swap => s"$start Swap assigns ${Shortcuts.html(now)} to the other shortcut."
      case _ => s"$start Try different keys."

  def text: String = taken(Shortcuts.text(held), Shortcuts.ticksText(holder.label))

/** An account's keys: its changes over the defaults, by a shortcut's ID. A change never leaves two live shortcuts on one key. */
final case class ShortcutKeys(changes: Map[String, String] = Map.empty):
  def keysOf(shortcut: Shortcut): String = changes.getOrElse(shortcut.id, shortcut.keys)

  def isChanged(shortcut: Shortcut): Boolean = changes.contains(shortcut.id)

  /** The keys a row answers to: a shortcut's keys, and its alias while it has its default; a fixed one's holds */
  def liveKeys(row: ShortcutRow): Set[String] = row match
    case shortcut: Shortcut => Set(keysOf(shortcut)) ++ shortcut.alias.filterNot(_ => isChanged(shortcut))
    case fixed: FixedShortcut => fixed.holds

  /** The row other than `row`, and other than `ignoring`, that has `keys` where `row` is live */
  def holderOf(keys: String, row: ShortcutRow, ignoring: Option[ShortcutRow] = None): Option[ShortcutRow] =
    Shortcuts.rows.find(
      other => other != row && !ignoring.contains(other) && other.screen.overlaps(row.screen) && liveKeys(other).contains(keys))

  /** Whether no two live shortcuts share a key */
  def isConsistent: Boolean = Shortcuts.rows.forall(row => liveKeys(row).forall(keys => holderOf(keys, row).isEmpty))

  private[models] def withKeys(updates: (Shortcut, String)*): ShortcutKeys =
    ShortcutKeys(updates.foldLeft(changes) {
      case (acc, (shortcut, keys)) => if keys == shortcut.keys then acc - shortcut.id else acc + (shortcut.id -> keys)
    })

  /** Why `keys` cannot be the shortcut's as they are, if another has them or the alias they bring back */
  def taken(shortcut: Shortcut, keys: String): Option[TakenKeys] =
    val now = keysOf(shortcut)
    val wanted = keys :: (withKeys(shortcut -> keys).liveKeys(shortcut) - keys).toList
    wanted.flatMap(held => holderOf(held, shortcut).map(held -> _)).headOption.map {
      case (held, other: Shortcut) =>
        TakenKeys(keys, held, other, swap = withKeys(shortcut -> keys, other -> now).isConsistent, now)
      case (held, fixed) => TakenKeys(keys, held, fixed, swap = false, now)
    }

  /**
   * Every key `shortcut` cannot simply take, with what pressing it would come to: what the editor knows before a press. They
   * include its own default while another shortcut has the alias.
   */
  def takenAround(shortcut: Shortcut): List[TakenKeys] =
    val live = Shortcuts.rows
      .filter(other => other != shortcut && other.screen.overlaps(shortcut.screen))
      .flatMap(liveKeys)
    (shortcut.keys :: live).distinct
      .flatMap(keys => taken(shortcut, keys))

  /** The shortcut given `keys`, swapping with the one that has them where it may; a refusal is `Left`, in words */
  def change(shortcut: Shortcut, keys: String): Either[String, (ShortcutKeys, ShortcutChange)] =
    if !Shortcuts.isValid(keys) then Left("Try a different key or combination.")
    else if keys == keysOf(shortcut) then Left("Shortcut unchanged.")
    else
      taken(shortcut, keys) match
        case Some(TakenKeys(_, _, other: Shortcut, true, now)) =>
          Right(withKeys(shortcut -> keys, other -> now) -> ShortcutChange.Swapped(other))
        case Some(refused) => Left(refused.text)
        case None =>
          val outcome = if keys == shortcut.keys then ShortcutChange.Reset(keys) else ShortcutChange.Changed(keys)
          Right(withKeys(shortcut -> keys) -> outcome)

  /**
   * The shortcut's keys as [[Shortcuts.html]] writes them, in an element of their own. Hidden while a guide figure is captured
   * (`scripts/guide-figures/stage.mjs`): its reader may have other keys.
   */
  def html(shortcut: Shortcut): String = s"""<span class="account-keys">${Shortcuts.html(keysOf(shortcut))}</span>"""

  /** A guide figure's hint as markup: `{id}` becomes that shortcut's keys, [[Shortcuts.ticksHtml]] writes the rest */
  def hintHtml(text: String): String =
    val words = ShortcutKeys.NAMED_SHORTCUT.pattern.split(text, -1).map(Shortcuts.ticksHtml)
    val keys = ShortcutKeys.NAMED_SHORTCUT.findAllMatchIn(text).map(named => html(Shortcuts.of(named.group(1))))
    words.head + keys.zip(words.tail).map(_ + _).mkString

  /** Each shortcut's live keys, as the key handlers of a page read them: its keys first, which a hint writes, then its alias */
  def toBrowserJson: ujson.Obj =
    ujson.Obj.from(
      Shortcuts.all.map(
        shortcut => shortcut.id -> ujson.Arr.from(keysOf(shortcut) :: shortcut.alias.filterNot(_ => isChanged(shortcut)).toList)))

  def toJson: String = ujson.write(ujson.Obj.from(changes.toList.sorted.map((id, keys) => id -> ujson.Str(keys))))

object ShortcutKeys:
  private val NAMED_SHORTCUT = """\{([a-z-]+)\}""".r

  /**
   * The keys stored for an account. What no longer fits the registry is dropped: an unknown shortcut, keys of another form, a
   * default, and changes whose keys other shortcuts have by now, as a default added since may: then the changes are taken in the
   * registry's order, each that keeps the keys apart. The stored order is no help: PostgreSQL's `jsonb` keeps its own.
   */
  def parse(json: String): ShortcutKeys =
    val values = Try(ujson.read(json).obj).toOption
    val stored = Shortcuts.all.flatMap(
      shortcut => values.flatMap(_.get(shortcut.id)).flatMap(_.strOpt).filter(Shortcuts.isValid).map(shortcut -> _))
    val all = ShortcutKeys().withKeys(stored*)
    if all.isConsistent then all
    else
      stored.foldLeft(ShortcutKeys()) {
        case (acc, change) =>
          val next = acc.withKeys(change)
          if next.isConsistent then next else acc
      }
