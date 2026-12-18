#!/usr/bin/env python3
# -*- coding: utf-8 -*-
"""
Vyme Agent subscription quota sample script (demo_subscription.py) - subscription-based Adaptive Card template

This script shows how to return declarative Adaptive Card quota data for a Vyme Agent provider.
Supports custom layouts for collapsed (compact) and expanded (body) states.
"""

import json
import os
import sys

def main():
    # Simulation subscription system 5h / 7d / 1m three-period balance
    data = {
        "type": "AdaptiveCard",
        "version": "1.5",
        "compact": {
            "type": "ColumnSet",
            "spacing": "Medium",
            "columns": [
                {
                    "type": "Column",
                    "width": "stretch",
                    "items": [
                        { "type": "TextBlock", "text": "5h 80%", "size": "Small", "weight": "Bolder", "color": "Good" },
                        { "type": "ProgressBar", "value": 80, "color": "Good", "height": 3 }
                    ]
                },
                {
                    "type": "Column",
                    "width": "stretch",
                    "items": [
                        { "type": "TextBlock", "text": "7d 65%", "size": "Small", "weight": "Bolder", "color": "Accent" },
                        { "type": "ProgressBar", "value": 65, "color": "Accent", "height": 3 }
                    ]
                },
                {
                    "type": "Column",
                    "width": "stretch",
                    "items": [
                        { "type": "TextBlock", "text": "1m 42%", "size": "Small", "weight": "Bolder", "color": "#8B5CF6" },
                        { "type": "ProgressBar", "value": 42, "color": "#8B5CF6", "height": 3 }
                    ]
                }
            ]
        },
        "body": [
            {
                "type": "ColumnSet",
                "columns": [
                    {
                        "type": "Column",
                        "width": "stretch",
                        "items": [
                            { "type": "TextBlock", "text": "5h cycle", "size": "Small", "isSubtle": True },
                            { "type": "TextBlock", "text": "80%", "size": "Medium", "weight": "Bolder", "color": "Good" },
                            { "type": "ProgressBar", "value": 80, "color": "Good" },
                            { "type": "TextBlock", "text": "4.0 / 5.0 hours", "size": "Small", "isSubtle": True }
                        ]
                    },
                    {
                        "type": "Column",
                        "width": "stretch",
                        "separator": True,
                        "items": [
                            { "type": "TextBlock", "text": "7d period", "size": "Small", "isSubtle": True },
                            { "type": "TextBlock", "text": "65%", "size": "Medium", "weight": "Bolder", "color": "Accent" },
                            { "type": "ProgressBar", "value": 65, "color": "Accent" },
                            { "type": "TextBlock", "text": "4.6 / 7.0 days", "size": "Small", "isSubtle": True }
                        ]
                    },
                    {
                        "type": "Column",
                        "width": "stretch",
                        "separator": True,
                        "items": [
                            { "type": "TextBlock", "text": "1m cycle", "size": "Small", "isSubtle": True },
                            { "type": "TextBlock", "text": "42%", "size": "Medium", "weight": "Bolder", "color": "#8B5CF6" },
                            { "type": "ProgressBar", "value": 42, "color": "#8B5CF6" },
                            { "type": "TextBlock", "text": "12.6 / 30 days", "size": "Small", "isSubtle": True }
                        ]
                    }
                ]
            }
        ]
    }

    print(json.dumps(data, ensure_ascii=False))

if __name__ == "__main__":
    main()
