"""Read public AWS list prices, without credentials or customer account access."""
import csv
import io
from urllib.request import urlopen

url = "https://pricing.us-east-1.amazonaws.com/offers/v1.0/aws/AmazonEC2/current/ap-southeast-2/index.csv"
with urlopen(url, timeout=80) as raw:
    stream = io.TextIOWrapper(raw, encoding="utf-8")
    for line in stream:
        if line.startswith('"SKU"'):
            break
        if "Publication Date" in line:
            print("CHECK", line.strip())
    found = {}
    for row in csv.DictReader(stream, fieldnames=next(csv.reader([line]))):
        if row["TermType"] != "OnDemand" or row["Currency"] != "USD":
            continue
        kind = row["Instance Type"]
        if (row["Location"] == "Asia Pacific (Sydney)" and row["Unit"] == "GB-Mo"
                and "gp3" in row["PriceDescription"].lower()
                and "outpost" not in row["PriceDescription"].lower()
                and any(v and v.endswith("-EBS:VolumeUsage.gp3") for v in row.values())):
            kind = "gp3"
        elif not (kind in ("t3.small", "t3.medium") and row["Operating System"] == "Linux"
                  and row["Tenancy"] == "Shared" and row["Pre Installed S/W"] == "NA"
                  and row["CapacityStatus"] == "Used" and row["Unit"] == "Hrs"):
            continue
        found[kind] = row["PricePerUnit"]
        print("CHECK", kind, row["SKU"], row["PriceDescription"], row["PricePerUnit"], row["Unit"])
        if len(found) == 3:
            break
    assert len(found) == 3, found
