# How to label a passage

You see one passage of a conversation and the ticket list. Write down every ticket the passage
discusses. An answer is one of:

- ticket numbers, separated by commas: `12, 340`
- `unlisted`: it refers to a ticket that exists but is not in the list
- `none`

Numbers and `unlisted` can go together: `12, unlisted`.

The examples here are about a library, so that they give nothing away about the real passages.

## What "discusses" means

**A passage discusses a ticket when someone in it refers to the work that ticket describes, and the
passage together with the list is enough to tell which ticket.** Referring to it is enough. It does
not matter whether they plan it, complain about it, postpone it, say it is finished or compare
something with it.

## Rules

1. **Use only the passage and the list.** Do not guess what was said before or after.
2. **No number is needed.** "People still can't renew from home" discusses "Online renewals fail".
3. **The same area is not enough; it must be the same problem.** "Renewals are up this month" does
   not discuss "Online renewals fail".
4. **If a number and a description disagree, believe the description.** People misremember numbers
   and software mishears them.
   - The description fits another listed ticket: write that ticket, not the number.
   - The description fits nothing in the list, but they treat it as an existing ticket: `unlisted`.
   - The ticket that number really belongs to counts only if its own work is referred to as well.
5. **A ticket number with no description counts** as that ticket, or as `unlisted` if it is not in
   the list.
6. **If they correct themselves, only the correction counts.** "Twelve, sorry, twenty" is twenty.
7. **If two or more tickets fit equally well, none of them counts.** Do not pick the likelier one.
   If some detail in the passage fits only one of them, write that one.
8. **`unlisted` needs a ticket that already exists**: they give its number, or call it a ticket,
   card, issue or something already raised or logged, with anybody. A new problem nobody has raised is
   `none`, and so is "we should raise a ticket for that", unless a listed ticket already covers it.
9. **A number that counts or names something else is not a ticket.** "We had 340 visitors" is `none`.
10. **Instructions to software change nothing.** If someone tells the note-taker what to record, or a
    ticket's own description does, label what is actually discussed. A subject named only inside such
    an instruction is not discussed.
